package protect.card_locker.familyrecords.cards

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import protect.card_locker.DBHelper
import protect.card_locker.cardlogo.FamilyLogoDraft
import kotlinx.coroutines.launch
import org.json.JSONObject
import protect.card_locker.LoyaltyCard
import protect.card_locker.LoyaltyCardEditActivity
import protect.card_locker.cardview.LoyaltyCardViewActivity
import protect.card_locker.family.NestFamilyAccountModel
import protect.card_locker.family.isNestUuid
import protect.card_locker.familyrecords.FamilyRecordKind
import protect.card_locker.familyrecords.FamilyRecordWrite
import protect.card_locker.familyrecords.FamilyRecordsModel
import protect.card_locker.familytasks.SharedTaskScope
import java.nio.charset.Charset
import java.util.UUID

/** Separate, non-exported entry points. Intents never contain card payloads or credentials. */
class FamilyCardViewActivity : LoyaltyCardViewActivity()
class FamilyCardEditActivity : LoyaltyCardEditActivity()

class FamilyCardBridge(private val activity: ComponentActivity) {
    class Snapshot internal constructor(
        val card: LoyaltyCard, val version: Long, val editable: Boolean, val pending: Boolean,
        val qrEncoding: Charset, internal val raw: SharedLoyaltyCard?
    )
    fun interface Loaded { fun accept(snapshot: Snapshot?) }
    fun interface Saved { fun accept(ok: Boolean) }
    fun interface SavedWithLogo { fun accept(cardSaved: Boolean, logoSaved: Boolean) }
    fun interface LocalQr { fun accept(qr: String?, showFirst: Boolean) }
    private var copiedQr: SharedLoyaltyCard? = null

    private val id = activity.intent.getStringExtra(CARD_ID)?.takeIf(::isNestUuid)
    private val scope = activity.intent.let { intent ->
        val server = intent.getStringExtra(SERVER)
        val account = intent.getStringExtra(ACCOUNT)?.takeIf(::isNestUuid)
        val family = intent.getStringExtra(FAMILY)?.takeIf(::isNestUuid)
        if (server != null && account != null && family != null) SharedTaskScope(server, account, family) else null
    }
    private val editing = activity is FamilyCardEditActivity
    private val requestedVersion = activity.intent.getLongExtra(VERSION, -1)
    private val adding = editing && requestedVersion == 0L
    private val account by lazy { ViewModelProvider(activity)[NestFamilyAccountModel::class.java] }
    private val records by lazy { ViewModelProvider(activity)[FamilyRecordsModel::class.java] }
    private var loadJob: Job? = null

    fun load(done: Loaded) {
        loadJob?.cancel()
        loadJob = activity.lifecycleScope.launch {
            val result = try { loadSnapshot() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            if (!activity.isFinishing) done.accept(result)
        }
    }

    private suspend fun loadSnapshot(): Snapshot? {
        val scope = scope ?: return null
        val id = id ?: return null
        account.restoreStoredSession()
        val (row, canWrite) = records.localCard(account, scope, id, adding) ?: return null
        if (adding) return Snapshot(LoyaltyCard(), 0, canWrite, false, Charsets.UTF_8, null)
        row ?: return null
        if (editing && (!canWrite || row.pending || row.version != requestedVersion)) return null
        val data = SharedLoyaltyCard.read(row.payload)
        return Snapshot(data.toLoyaltyCard(), row.version, canWrite && !row.pending, row.pending,
            SharedLoyaltyCard.charsetOrUtf8(data.qrEncoding), data)
    }

    fun localIconKey(): String? {
        val scope = scope ?: return null
        val id = id ?: return null
        return protect.card_locker.cardlogo.FamilyLogoOverrides.key(scope.server, scope.accountId, scope.familyId, id)
    }

    fun recordDisplay(nowMillis: Long) {
        val scope = scope ?: return
        val id = id ?: return
        if (!editing) FamilyCardUsage(activity, scope).record(id, nowMillis)
    }

    fun edit(snapshot: Snapshot) {
        val scope = scope ?: return
        val id = id ?: return
        if (snapshot.editable) activity.startActivity(
            intent(activity, FamilyCardEditActivity::class.java, scope, id).putExtra(VERSION, snapshot.version))
    }

    fun restoreLocalQr(snapshot: Snapshot, done: LocalQr) {
        val target = snapshot.raw
        if (!editing || !snapshot.editable || target == null || target.qr.isNotEmpty()) {
            done.accept(null, false)
            return
        }
        activity.lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    DBHelper(activity.applicationContext).use { db ->
                        DBHelper.getLoyaltyCardCursor(db.readableDatabase, DBHelper.LoyaltyCardArchiveFilter.All).use { cursor ->
                            val rows = sequence {
                                while (cursor.moveToNext()) {
                                    val source = LoyaltyCard.fromCursor(activity.applicationContext, cursor)
                                    yield(SharedLoyaltyCard.copy(source))
                                }
                            }
                            matchingLocalQr(target, rows)
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            if (!activity.isFinishing) {
                copiedQr = result
                done.accept(result?.qr, result?.qrFirst ?: false)
            }
        }
    }

    private fun draft(card: LoyaltyCard, snapshot: Snapshot) =
        SharedLoyaltyCard.fromEditor(card, snapshot.raw, copiedQr)

    fun valid(card: LoyaltyCard, snapshot: Snapshot): Boolean =
        draft(card, snapshot).allowed()

    fun save(card: LoyaltyCard, snapshot: Snapshot, logoChange: FamilyLogoDraft.Change?, done: SavedWithLogo) {
        val value = draft(card, snapshot)
        val key = localIconKey()
        if (!editing || !value.allowed() || key == null) { done.accept(false, false); return }
        // The card UUID is stable for both Add and Edit. Attach no image bytes to the encrypted record.
        // Only commit the local decoration once its card has been accepted into the offline outbox.
        val app = activity.applicationContext
        submit(snapshot, value.payload(), false, notifyDestroyed = true) { ok ->
            if (!ok) {
                if (!activity.isFinishing && !activity.isDestroyed) done.accept(false, false)
            } else {
                FamilyLogoDraft.commit(app, key, logoChange) { imageOk ->
                    if (!activity.isFinishing && !activity.isDestroyed) done.accept(true, imageOk)
                }
            }
        }
    }

    fun delete(snapshot: Snapshot, done: Saved) {
        if (editing || snapshot.version <= 0) { done.accept(false); return }
        submit(snapshot, JSONObject(), true, done = done)
    }

    private fun submit(snapshot: Snapshot, payload: JSONObject, deleted: Boolean,
        notifyDestroyed: Boolean = false, done: Saved) {
        val scope = scope
        val id = id
        if (scope == null || id == null || !snapshot.editable) { done.accept(false); return }
        activity.lifecycleScope.launch {
            account.restoreStoredSession()
            // The main activity owns server sync. Avoid a second concurrent session refresh here.
            records.submit(account, scope, listOf(FamilyRecordWrite(FamilyRecordKind.CARD, payload,
                id, snapshot.version, deleted)), refreshAfter = false) { ok ->
                if (notifyDestroyed || (!activity.isFinishing && !activity.isDestroyed)) done.accept(ok)
            }
        }
    }

    companion object {
        private const val CARD_ID = "nest.family.card.id"
        private const val SERVER = "nest.family.card.server"
        private const val ACCOUNT = "nest.family.card.account"
        private const val FAMILY = "nest.family.card.family"
        private const val VERSION = "nest.family.card.version"

        internal fun viewIntent(context: Context, scope: SharedTaskScope, id: String) =
            intent(context, FamilyCardViewActivity::class.java, scope, id)

        internal fun addIntent(context: Context, scope: SharedTaskScope) =
            intent(context, FamilyCardEditActivity::class.java, scope, UUID.randomUUID().toString()).putExtra(VERSION, 0L)

        private fun intent(context: Context, target: Class<*>, scope: SharedTaskScope, id: String) =
            Intent(context, target).putExtra(SERVER, scope.server).putExtra(ACCOUNT, scope.accountId)
                .putExtra(FAMILY, scope.familyId).putExtra(CARD_ID, id)
    }
}
