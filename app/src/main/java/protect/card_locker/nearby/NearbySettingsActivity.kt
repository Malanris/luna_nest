package protect.card_locker.nearby

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import protect.card_locker.CatimaAppCompatActivity
import protect.card_locker.DBHelper
import protect.card_locker.NestTheme
import protect.card_locker.R
import protect.card_locker.family.NestFamilyAccountModel
import protect.card_locker.family.NestFamilyCipher
import protect.card_locker.family.NestLocalProfileGuard
import protect.card_locker.familyrecords.FamilyRecordKind
import protect.card_locker.familyrecords.FamilyRecordStore
import protect.card_locker.familytasks.SharedTaskScope

/** Separate settings screen; does not start nearby search, poll location, nor sync family data.
 * For aliases, it reads only the existing current-scope card titles from local storage.
 */
class NearbySettingsActivity : CatimaAppCompatActivity() {
    private var enabled by mutableStateOf(false)
    private var permission by mutableStateOf(false)
    private val requestPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permission = hasNearbyPermission(this)
    }

    private fun setNearbyEnabled(value: Boolean) {
        enabled = value
        getSharedPreferences(NEARBY_PREFS, MODE_PRIVATE).edit().putBoolean(NEARBY_ENABLED, value).apply()
        permission = hasNearbyPermission(this)
        if (value && !permission) allowLocation()
    }

    private fun allowLocation() {
        permission = hasNearbyPermission(this)
        if (!permission) requestPermission.launch(arrayOf(
            Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        enabled = nearbySearchSettings(this).enabled
        permission = hasNearbyPermission(this)
        val account = ViewModelProvider(this)[NestFamilyAccountModel::class.java]
        setContentView(ComposeView(this).apply {
            setContent {
                val accountState by account.state.collectAsState()
                val isFamily = remember(accountState.account?.id, accountState.busy) {
                    NestLocalProfileGuard(this@NearbySettingsActivity).restrictToPrimary()
                }
                var cards by remember(isFamily, accountState.account?.id, accountState.activeFamily?.id, accountState.serverUrl) {
                    mutableStateOf<List<NearbyCard>>(emptyList())
                }
                var scope by remember(isFamily, accountState.account?.id, accountState.activeFamily?.id, accountState.serverUrl) {
                    mutableStateOf(if (isFamily) "family-unavailable" else "local")
                }
                LaunchedEffect(isFamily, accountState.account?.id, accountState.activeFamily?.id,
                    accountState.serverUrl, accountState.hasFamilyKey) {
                    try {
                        if (isFamily) {
                            val local = account.localScope() ?: return@LaunchedEffect
                            val sharedScope = SharedTaskScope(local.serverUrl, local.account.id, local.family.id)
                            val result = withContext(Dispatchers.IO) {
                                val projection = FamilyRecordStore.get(this@NearbySettingsActivity).projection(sharedScope)
                                val rows = projection.snapshots.associateBy { it.id }.toMutableMap()
                                projection.queue.filterNot { it.blocked }.forEach { rows[it.envelope.id] = it.envelope }
                                rows.values.filter { !it.deleted && it.kind == FamilyRecordKind.CARD }.mapNotNull { envelope ->
                                    val bytes = NestFamilyCipher.decrypt(local.familyKey, envelope.ciphertext, envelope.aad(local.family.id))
                                    try {
                                        JSONObject(bytes.toString(Charsets.UTF_8)).optString("name")
                                            .takeIf(String::isNotBlank)?.let { NearbyCard(envelope.id, it) }
                                    } finally { bytes.fill(0) }
                                }
                            }
                            // Confirm scope did not change while opening the local cache.
                            val current = account.localScope()
                            if (current != null && current.serverUrl == local.serverUrl && current.account.id == local.account.id &&
                                current.family.id == local.family.id) {
                                scope = "${local.serverUrl}\u0000${local.account.id}\u0000${local.family.id}"
                                cards = result
                            }
                        } else {
                            cards = withContext(Dispatchers.IO) {
                                DBHelper(this@NearbySettingsActivity).use { helper ->
                                    helper.readableDatabase.query(DBHelper.LoyaltyCardDbIds.TABLE,
                                        arrayOf(DBHelper.LoyaltyCardDbIds.ID, DBHelper.LoyaltyCardDbIds.STORE),
                                        "${DBHelper.LoyaltyCardDbIds.ARCHIVE_STATUS}=0", null, null, null, null).use { cursor ->
                                        buildList {
                                            while (cursor.moveToNext()) {
                                                val title = cursor.getString(1).orEmpty()
                                                if (title.isNotBlank()) add(NearbyCard(cursor.getInt(0).toString(), title))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { cards = emptyList() }
                }
                NestTheme(this@NearbySettingsActivity) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
                            .verticalScroll(rememberScrollState()).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            TextButton(onClick = { finish() }) { Text(stringResource(R.string.nearby_settings_back)) }
                            Text(stringResource(R.string.nearby_settings_title), style = MaterialTheme.typography.headlineSmall)
                            NearbySettingsPanel(cards, scope, enabled, permission,
                                onEnable = { setNearbyEnabled(true) }, onDisable = { setNearbyEnabled(false) },
                                onAllowLocation = ::allowLocation, familyServer = accountState.serverUrl)
                        }
                    }
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        enabled = nearbySearchSettings(this).enabled
        permission = hasNearbyPermission(this)
    }

    companion object {
        fun intent(context: Context) = Intent(context, NearbySettingsActivity::class.java)
    }
}
