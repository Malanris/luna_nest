package protect.card_locker.familyrecords

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import protect.card_locker.family.NestFamilyAccountModel
import protect.card_locker.family.NestFamilyApiException
import protect.card_locker.family.NestFamilyCipher
import protect.card_locker.family.NestFamilyLocalScope
import protect.card_locker.family.NestFamilySyncSession
import protect.card_locker.family.isNestUuid
import protect.card_locker.familytasks.SharedTaskScope
import protect.card_locker.pantry.pantryAmount
import protect.card_locker.pantry.pantryIdentity
import java.util.UUID

internal data class RecordConflict(val operation: String, val record: FamilyRecord, val deleted: Boolean)
internal data class FamilyRecordsState(
    val scope: SharedTaskScope? = null, val records: List<FamilyRecord> = emptyList(),
    val conflicts: List<RecordConflict> = emptyList(), val waiting: Int = 0, val working: Boolean = false,
    val activated: Boolean = false, val offline: Boolean = false, val serverUnavailable: Boolean = false, val error: Boolean = false,
    val pantryAvailable: Boolean = false, val pantryNeedsUpgrade: Boolean = false
)

internal class FamilyRecordsModel(app: Application) : AndroidViewModel(app) {
    private val store = FamilyRecordStore.get(app)
    private val lock = Mutex()
    private val current = MutableStateFlow(FamilyRecordsState())
    val state = current.asStateFlow()

    fun clear() { current.value = FamilyRecordsState() }

    suspend fun refresh(account: NestFamilyAccountModel) = withContext(Dispatchers.IO) {
        lock.withLock {
            var local: NestFamilyLocalScope? = null
            try {
                local = account.localScope()
                if (local == null) return@withLock clear()
                if (current.value.scope != local.scope()) project(local)
                var session = account.syncSession() ?: return@withLock project(local, offline = true)
                check(session.scope() == local.scope())
                val pantryAvailable = try {
                    exchange(session)
                } catch (e: NestFamilyApiException) {
                    if (e.status != 401) throw e
                    session = account.syncSession(forceRefresh = true) ?: return@withLock project(local, offline = true)
                    check(session.scope() == local.scope())
                    exchange(session)
                }
                if (account.localScope()?.scope() == local.scope()) project(local, pantryOverride = pantryAvailable) else clear()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (local == null) { current.value = FamilyRecordsState(error = true); return@withLock }
                try {
                    if (e is NestFamilyApiException && e.status == 404) {
                        try { account.refreshAfterMissingFamily(local) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Network failure is not proof of revocation. */ }
                    }
                    if (account.localScope()?.scope() != local.scope()) clear()
                    else project(local, offline = true, unavailable = e is NestFamilyApiException && e.status == 404)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    current.value = FamilyRecordsState(error = true)
                }
            }
        }
    }

    private fun exchange(session: NestFamilySyncSession): Boolean? {
        val scope = session.scope()
        // Check the route and catch up before sending any local changes; e2 servers have no records endpoint.
        pull(session, scope, 6)
        val pantry = pullPantry(session, scope, 6)
        store.projection(scope).queue.filterNot { it.blocked || (it.envelope.kind.isPantry && pantry != true) }
            .take(40).forEach { q ->
            val sent = q.envelope
            try {
                val response = session.api.pushRecord(session.accessToken, scope.familyId, sent)
                check(response.copy(sequence = 0) == sent)
                store.acknowledge(scope, response)
            } catch (e: NestFamilyApiException) {
                if (sent.kind == FamilyRecordKind.PANTRY_MOVEMENT && e.status == 409) {
                    // Another device may already have sent the same purchase occurrence. Drop only
                    // that redundant pending event once the authenticated snapshot matches.
                    pullPantry(session, scope, 6)
                    val projection = store.projection(scope)
                    val duplicate = projection.snapshots.firstOrNull {
                        it.id == sent.id && it.kind == sent.kind && !it.deleted
                    }
                    val prior = duplicate?.let { decode(session.familyKey, scope.familyId, it) }
                    val proposed = decode(session.familyKey, scope.familyId, sent)
                    val purchase = proposed.optString("purchase_source")
                    val delta = pantryAmount(proposed.optString("delta"))
                    fun product(id: String): Pair<String, String>? =
                        (projection.snapshots + projection.queue.filterNot { it.blocked }.map { it.envelope })
                            .firstOrNull { it.id == id && it.kind == FamilyRecordKind.PANTRY_ITEM && !it.deleted }
                            ?.let { decode(session.familyKey, scope.familyId, it) }
                            ?.let { pantryIdentity(it.optString("name"), it.optString("unit")) }
                    val newProduct = product(proposed.optString("parent_id"))
                    if (purchase.isNotBlank() && prior != null && prior.optString("purchase_source") == purchase &&
                        delta != null && pantryAmount(prior.optString("delta"))?.compareTo(delta) == 0 &&
                        newProduct != null && product(prior.optString("parent_id")) == newProduct) {
                        store.dropPending(scope, sent.op)
                    } else store.flag(scope, sent.op)
                } else if (e.status in setOf(400, 403, 409, 422)) store.flag(scope, sent.op) else throw e
            }
        }
        pull(session, scope, 4)
        return if (pantry == true) pullPantry(session, scope, 4) else pantry
    }

    // True: supported; false: an answered request returned the old envelope;
    // null: unknown (transient failure, malformed data or no response).
    private fun pullPantry(session: NestFamilySyncSession, scope: SharedTaskScope, pages: Int): Boolean? = try {
        pull(session, scope, pages, pantry = true)
    } catch (e: CancellationException) {
        throw e
    } catch (e: NestFamilyApiException) {
        if (e.status == 401) throw e
        null
    } catch (_: Exception) {
        // Pantry capability failure or an invalid pantry page must not block the core stream.
        null
    }

    private fun pull(session: NestFamilySyncSession, scope: SharedTaskScope, pages: Int,
        pantry: Boolean = false): Boolean {
        repeat(pages) {
            val cursor = store.cursor(scope, pantry)
            val page = if (pantry) session.api.pantryRecords(session.accessToken, scope.familyId, cursor) ?: return false
                else session.api.records(session.accessToken, scope.familyId, cursor)
            var seen = cursor
            page.records.forEach { row ->
                check(row.sequence > seen && row.kind.isPantry == pantry)
                decode(session.familyKey, scope.familyId, row)
                seen = row.sequence
            }
            check(page.cursor == seen && (!page.more || seen > cursor))
            store.applyPage(scope, page.records, page.cursor, pantry)
            if (!page.more) return true
        }
        return true
    }

    /** Reads only the requested card and never obtains or refreshes an access token. */
    suspend fun localCard(account: NestFamilyAccountModel, scope: SharedTaskScope, id: String,
        adding: Boolean): Pair<FamilyRecord?, Boolean>? = withContext(Dispatchers.IO) {
        val local = account.localScope() ?: return@withContext null
        if (local.scope() != scope || !isNestUuid(id)) return@withContext null
        val p = store.projection(scope)
        val writable = local.family.role in setOf("admin", "editor") && store.activated(scope)
        val pending = p.queue.firstOrNull { !it.blocked && it.envelope.id == id }
        val server = p.snapshots.firstOrNull { it.id == id }
        if (adding) return@withContext if (writable && pending == null && server == null) null to true else null
        val e = pending?.envelope ?: server ?: return@withContext null
        if (e.deleted || e.kind != FamilyRecordKind.CARD) return@withContext null
        val row = FamilyRecord(e.id, e.kind, decode(local.familyKey, scope.familyId, e), e.version, pending != null)
        if (account.localScope()?.scope() == scope) row to writable else null
    }

    fun submit(account: NestFamilyAccountModel, scope: SharedTaskScope, writes: List<FamilyRecordWrite>,
        refreshAfter: Boolean = true, done: (Boolean) -> Unit) {
        // Detach UI JSON before IO; never retain an editable reference to a confirmed draft.
        val input = writes.map { it.copy(payload = JSONObject(it.payload.toString())) }
        mutate(account, scope, done, refreshAfter) { local ->
            require(local.family.role in setOf("editor", "admin"))
            require(input.size in 1..500 && input.map { it.id }.toSet().size == input.size)
            if (input.any { it.kind.isPantry }) {
                require(current.value.scope == scope && current.value.pantryAvailable)
                require(input.filter { it.kind == FamilyRecordKind.PANTRY_MOVEMENT }
                    .all { it.expectedVersion == 0L && !it.deleted })
            }
            val projection = store.projection(scope)
            val prior = projection.snapshots.associateBy { it.id }
            val outstanding = projection.queue.map { it.envelope.id }.toSet()
            val changes = input.map { item ->
                require(isNestUuid(item.id) && item.id !in outstanding && item.expectedVersion in 0 until Long.MAX_VALUE)
                val old = prior[item.id]
                check(if (old == null) item.expectedVersion == 0L && !item.deleted
                    else !old.deleted && old.kind == item.kind && old.version == item.expectedVersion)
                encrypted(local, scope, item)
            }
            check(account.localScope()?.scope() == scope)
            store.enqueue(scope, changes)
        }
    }

    suspend fun importPreview(scope: SharedTaskScope, account: NestFamilyAccountModel): FamilyImport =
        withContext(Dispatchers.IO) {
            check(account.localScope()?.scope() == scope)
            readFamilyImport(getApplication())
        }

    fun activate(account: NestFamilyAccountModel, scope: SharedTaskScope, preview: FamilyImport, done: (Boolean) -> Unit) =
        mutate(account, scope, done) { local ->
            require(local.family.role in setOf("admin", "editor"))
            require(preview.writes.size <= 10_000)
            if (!store.activated(scope)) {
                val writes = preview.writes.map { encrypted(local, scope, it) }
                check(account.localScope()?.scope() == scope)
                store.activate(scope, writes)
            }
        }

    private fun encrypted(local: NestFamilyLocalScope, scope: SharedTaskScope, write: FamilyRecordWrite): RecordEnvelope {
        val header = RecordEnvelope(UUID.randomUUID().toString(), write.id, write.kind, local.account.id,
            write.expectedVersion + 1, write.deleted, "")
        val plain = write.payload.toString().toByteArray(Charsets.UTF_8)
        return try {
            require(plain.size <= 48 * 1024)
            header.copy(ciphertext = NestFamilyCipher.encrypt(local.familyKey, plain, header.aad(scope.familyId)))
        } finally { plain.fill(0) }
    }

    fun discard(account: NestFamilyAccountModel, scope: SharedTaskScope, operation: String) =
        mutate(account, scope, {}) { store.discard(scope, operation) }

    private fun mutate(account: NestFamilyAccountModel, scope: SharedTaskScope, done: (Boolean) -> Unit,
        refreshAfter: Boolean = true, action: suspend (NestFamilyLocalScope) -> Unit) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                lock.withLock {
                    try {
                        val local = account.localScope() ?: return@withLock false
                        check(local.scope() == scope)
                        action(local)
                        if (account.localScope()?.scope() == scope)
                            project(local, offline = current.value.offline, unavailable = current.value.serverUnavailable,
                                pantryOverride = current.value.takeIf { it.scope == scope }?.let {
                                    when {
                                        it.pantryAvailable -> true
                                        it.pantryNeedsUpgrade -> false
                                        else -> null
                                    }
                                })
                        true
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { current.value = current.value.copy(error = true); false }
                }
            }
            done(ok)
            if (ok && refreshAfter) refresh(account)
        }
    }

    private fun project(local: NestFamilyLocalScope, working: Boolean = false, offline: Boolean = false,
        unavailable: Boolean = false, pantryOverride: Boolean? = null) {
        val scope = local.scope()
        val p = store.projection(scope)
        val rows = p.snapshots.associateBy { it.id }.toMutableMap()
        val waiting = p.queue.filterNot { it.blocked }.associateBy { it.envelope.id }
        waiting.forEach { (id, q) -> rows[id] = q.envelope }
        fun display(e: RecordEnvelope, pending: Boolean) = FamilyRecord(e.id, e.kind, decode(local.familyKey, scope.familyId, e), e.version, pending)
        val visible = rows.values.filterNot { it.deleted }.map { display(it, it.id in waiting) }
        val errors = p.queue.filter { it.blocked }.map { RecordConflict(it.envelope.op, display(it.envelope, true), it.envelope.deleted) }
        val previous = current.value.takeIf { it.scope == scope }
        val pantryNeedsUpgrade = pantryOverride?.let { !it } ?: (previous?.pantryNeedsUpgrade == true)
        val pantryAvailable = !pantryNeedsUpgrade && (pantryOverride ?: store.pantryAvailable(scope))
        val next = FamilyRecordsState(scope, visible, errors, waiting.size, working, store.activated(scope), offline,
            unavailable, pantryAvailable = pantryAvailable, pantryNeedsUpgrade = pantryNeedsUpgrade)
        if (!stableFamilyProjection(current.value, next)) current.value = next
    }

    private fun decode(key: String, familyId: String, e: RecordEnvelope): JSONObject {
        val bytes = NestFamilyCipher.decrypt(key, e.ciphertext, e.aad(familyId))
        return try { JSONObject(bytes.toString(Charsets.UTF_8)) } finally { bytes.fill(0) }
    }

    private fun NestFamilyLocalScope.scope() = SharedTaskScope(serverUrl, account.id, family.id)
    private fun NestFamilySyncSession.scope() = SharedTaskScope(serverUrl, account.id, family.id)
}

/** JSON payloads are reconstructed on each pull; do not recompose an unchanged projection. */
internal fun stableFamilyProjection(old: FamilyRecordsState, next: FamilyRecordsState): Boolean {
    if (old.copy(records = emptyList(), conflicts = emptyList()) !=
        next.copy(records = emptyList(), conflicts = emptyList())) return false
    fun same(a: FamilyRecord, b: FamilyRecord): Boolean =
        a.id == b.id && a.kind == b.kind && a.version == b.version &&
            a.pending == b.pending && a.payload.toString() == b.payload.toString()
    return old.records.size == next.records.size && old.records.zip(next.records).all { (a, b) -> same(a, b) } &&
        old.conflicts.size == next.conflicts.size && old.conflicts.zip(next.conflicts).all { (a, b) ->
            a.operation == b.operation && a.deleted == b.deleted && same(a.record, b.record)
        }
}
