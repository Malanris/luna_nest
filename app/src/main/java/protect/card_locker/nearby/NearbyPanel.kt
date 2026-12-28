package protect.card_locker.nearby

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import protect.card_locker.R
import java.security.MessageDigest
import kotlin.math.roundToInt

internal const val NEARBY_PREFS = "nest_nearby_cards"
internal const val NEARBY_ENABLED = "enabled"
private const val OFFLINE_ONLY = "offline_only"

private fun chainPreferenceKey(scope: String, card: NearbyCard): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$scope\u0000${card.id}".toByteArray(Charsets.UTF_8))
    return "chain_" + digest.joinToString("") { "%02x".format(it.toInt() and 255) }
}

@Composable
internal fun NearbyCardsPanel(
    cards: List<NearbyCard>, scope: String, enabled: Boolean, permission: Boolean,
    visible: Boolean, onEnable: () -> Unit, onDisable: () -> Unit,
    onOpenCard: (String) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(NEARBY_PREFS, Context.MODE_PRIVATE) }
    var revision by remember(scope) { mutableIntStateOf(0) }
    var consent by remember(scope) { mutableStateOf(false) }
    var configure by remember(scope) { mutableStateOf(false) }
    var selected by remember(scope) { mutableStateOf<NearbyCard?>(null) }
    var alias by remember(scope) { mutableStateOf("") }
    var state by remember(scope) { mutableStateOf(NearbyState()) }
    var refresh by remember(scope) { mutableIntStateOf(0) }
    var sources by remember { mutableStateOf(false) }
    var offlineOnly by remember { mutableStateOf(prefs.getBoolean(OFFLINE_ONLY, false)) }
    var keyConfigured by remember { mutableStateOf(false) }
    var keyDialog by remember { mutableStateOf(false) }
    var apiKey by remember { mutableStateOf("") }
    var keyError by remember { mutableStateOf(false) }
    var packError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var packs by remember { mutableStateOf<List<OfflinePack>>(emptyList()) }
    var deletePack by remember { mutableStateOf<OfflinePack?>(null) }
    val coroutineScope = rememberCoroutineScope()
    suspend fun reloadSources() {
        val (installed, configured) = withContext(Dispatchers.IO) {
            OfflineNearbyPacks.list(context.applicationContext) to GeoapifyPlaces.configured(context.applicationContext)
        }
        packs = installed
        keyConfigured = configured
    }
    LaunchedEffect(sources) { if (sources) reloadSources() }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                busy = true
                packError = false
                try {
                    withContext(Dispatchers.IO) { OfflineNearbyPacks.importUri(context.applicationContext, uri) }
                    reloadSources()
                    NearbyPlaces.clear()
                    refresh++
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { packError = true }
                finally { busy = false }
            }
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapped = remember(cards, scope, revision) {
        cards.map { card ->
            card.copy(network = prefs.getString(chainPreferenceKey(scope, card), null)?.takeIf(String::isNotBlank) ?: card.title)
        }
    }
    LaunchedEffect(scope, enabled, permission, visible, refresh, mapped, lifecycle, offlineOnly) {
        if (!enabled || !permission) {
            state = NearbyState()
            NearbyPlaces.clear()
        } else if (visible && cards.isNotEmpty()) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                try {
                    // One query when entering Home; a new cell may be checked while Home stays visible.
                    while (true) {
                        state = NearbyState(NearbyStatus.SEARCHING)
                        state = NearbyPlaces.find(context.applicationContext, offlineOnly, mapped)
                        delay(5 * 60_000L)
                    }
                } finally { state = NearbyState() }
            }
        } else state = NearbyState()
    }
    val matches = remember(mapped, state) {
        val snapshot = state
        val fix = snapshot.fix
        if (snapshot.status == NearbyStatus.READY && fix != null) matchNearbyCards(mapped, fix, snapshot.places)
        else emptyList()
    }
    Card(modifier = Modifier.fillMaxWidth().testTag("nest_nearby_cards"), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.nearby_title), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary)
            when {
                !enabled -> {
                    Text(stringResource(R.string.nearby_enable_summary), style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { consent = true }, modifier = Modifier.testTag("nearby_enable")) {
                        Text(stringResource(R.string.nearby_enable))
                    }
                }
                !permission -> {
                    Text(stringResource(R.string.nearby_permission_needed), style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = onEnable) { Text(stringResource(R.string.nearby_allow_location)) }
                    TextButton(onClick = {
                        runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}"))) }
                    }) { Text(stringResource(R.string.nearby_permission_settings)) }
                }
                cards.isEmpty() -> Text(stringResource(R.string.nearby_no_cards))
                state.status == NearbyStatus.SEARCHING -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.nearby_searching))
                    }
                }
                state.status == NearbyStatus.NO_LOCATION -> Text(stringResource(R.string.nearby_no_location))
                state.status == NearbyStatus.IMPRECISE -> Text(stringResource(R.string.nearby_imprecise))
                state.status == NearbyStatus.UNAVAILABLE -> Text(stringResource(R.string.nearby_unavailable))
                state.status == NearbyStatus.NO_OFFLINE_PACK -> Text(stringResource(R.string.nearby_no_offline_pack))
                state.status == NearbyStatus.READY && matches.isEmpty() -> Text(stringResource(R.string.nearby_no_matches))
                state.status == NearbyStatus.READY -> matches.take(6).forEach { match ->
                    OutlinedButton(onClick = { onOpenCard(match.card.id) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(match.card.title, style = MaterialTheme.typography.titleSmall)
                            // Round and explicitly approximate even for a precise fix: OSM may provide a building centre.
                            val meters = ((match.distanceMeters / 100).roundToInt() * 100).coerceAtLeast(100)
                            Text(stringResource(R.string.nearby_distance, meters), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            if (enabled) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    if (permission && cards.isNotEmpty()) TextButton(
                        onClick = { refresh++ }, enabled = state.status != NearbyStatus.SEARCHING
                    ) { Text(stringResource(R.string.nearby_refresh)) }
                    TextButton(onClick = onDisable) { Text(stringResource(R.string.nearby_disable)) }
                }
                when (state.source) {
                    NearbySource.OFFLINE -> {
                        Text(stringResource(R.string.nearby_local_source), style = MaterialTheme.typography.labelSmall)
                        state.packs.forEach { pack ->
                            Text("${pack.region} · ${pack.attribution} · ${pack.license}",
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    NearbySource.GEOAPIFY -> {
                        TextButton(onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GeoapifyPlaces.ATTRIBUTION_URL))) }
                        }) { Text("Powered by Geoapify • © OpenStreetMap contributors", style = MaterialTheme.typography.labelSmall) }
                        TextButton(onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright"))) }
                        }) { Text("OpenStreetMap", style = MaterialTheme.typography.labelSmall) }
                    }
                    else -> if (!offlineOnly) TextButton(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright"))) }
                    }) { Text("© OpenStreetMap contributors", style = MaterialTheme.typography.labelSmall) }
                }
            }
            TextButton(onClick = { sources = true }) { Text(stringResource(R.string.nearby_sources)) }
            if (cards.isNotEmpty()) TextButton(onClick = { configure = true }) {
                Text(stringResource(R.string.nearby_configure_network))
            }
        }
    }
    if (sources) AlertDialog(
        onDismissRequest = { if (!busy) { sources = false; packError = false } },
        title = { Text(stringResource(R.string.nearby_sources)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(stringResource(R.string.nearby_sources_help), style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.nearby_offline_only), Modifier.weight(1f))
                        Switch(checked = offlineOnly, onCheckedChange = {
                            offlineOnly = it
                            prefs.edit().putBoolean(OFFLINE_ONLY, it).apply()
                            coroutineScope.launch { NearbyPlaces.clear(); refresh++ }
                        }, enabled = !busy)
                    }
                    Text(stringResource(R.string.nearby_offline_packs), style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/gzip", "application/x-gzip", "application/octet-stream", "*/*")) },
                        enabled = !busy) { Text(stringResource(R.string.nearby_import_pack)) }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (packError) Text(stringResource(R.string.nearby_pack_error), color = MaterialTheme.colorScheme.error)
                    if (packs.isEmpty()) Text(stringResource(R.string.nearby_pack_empty), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/Malanris/luna_nest/tree/feature/nearby-sources-0.2.6/tools/nearby"))) }
                    }) { Text(stringResource(R.string.nearby_pack_docs)) }
                }
                items(packs, key = { it.id }) { pack ->
                    Column(Modifier.fillMaxWidth()) {
                        Text("${pack.region} · ${pack.source}")
                        Text(stringResource(R.string.nearby_pack_info, pack.count, pack.sourceRelease.ifBlank { pack.generatedAt }), style = MaterialTheme.typography.bodySmall)
                        Text("${pack.attribution} · ${pack.license}", style = MaterialTheme.typography.labelSmall)
                        if (pack.sourceUrl.isNotBlank()) Text(pack.sourceUrl, style = MaterialTheme.typography.labelSmall)
                        TextButton(onClick = { deletePack = pack }, enabled = !busy) { Text(stringResource(R.string.nearby_remove_pack)) }
                    }
                }
                item {
                    HorizontalDivider()
                    Text("Geoapify", style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(if (keyConfigured) R.string.nearby_geoapify_configured else R.string.nearby_geoapify_not_configured),
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(enabled = !busy, onClick = {
                        apiKey = ""; keyError = false; keyDialog = true
                    }) { Text(stringResource(R.string.nearby_geoapify_key)) }
                    if (keyConfigured) TextButton(enabled = !busy, onClick = {
                        coroutineScope.launch {
                            keyError = !withContext(Dispatchers.IO) { GeoapifyPlaces.saveApiKey(context.applicationContext, "") }
                            reloadSources(); NearbyPlaces.clear(); refresh++
                        }
                    }) { Text(stringResource(R.string.nearby_geoapify_remove)) }
                    if (keyError && !keyDialog) Text(stringResource(R.string.nearby_key_error), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://myprojects.geoapify.com/"))) }
                    }) { Text(stringResource(R.string.nearby_geoapify_register)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { sources = false; packError = false }, enabled = !busy) { Text(stringResource(R.string.nearby_done)) } }
    )
    if (keyDialog) AlertDialog(
        onDismissRequest = { keyDialog = false; apiKey = ""; keyError = false },
        title = { Text(stringResource(R.string.nearby_geoapify_key)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.nearby_geoapify_consent), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(apiKey, { apiKey = it.take(128); keyError = false }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    label = { Text("API key") }, isError = keyError)
                if (keyError) Text(stringResource(R.string.nearby_key_error), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(onClick = {
            coroutineScope.launch {
                val ok = withContext(Dispatchers.IO) { GeoapifyPlaces.saveApiKey(context.applicationContext, apiKey) }
                keyError = !ok
                if (ok) { apiKey = ""; keyDialog = false; reloadSources(); NearbyPlaces.clear(); refresh++ }
            }
        }, enabled = apiKey.isNotBlank()) { Text(stringResource(R.string.nearby_save)) } },
        dismissButton = { TextButton(onClick = { keyDialog = false; apiKey = ""; keyError = false }) { Text(stringResource(android.R.string.cancel)) } }
    )
    deletePack?.let { pack -> AlertDialog(
        onDismissRequest = { deletePack = null },
        title = { Text(stringResource(R.string.nearby_remove_pack)) },
        text = { Text(pack.region) },
        confirmButton = { TextButton(onClick = {
            deletePack = null
            coroutineScope.launch {
                packError = !withContext(Dispatchers.IO) { OfflineNearbyPacks.remove(context.applicationContext, pack.id) }
                reloadSources(); NearbyPlaces.clear(); refresh++
            }
        }) { Text(stringResource(R.string.nearby_remove_pack)) } },
        dismissButton = { TextButton(onClick = { deletePack = null }) { Text(stringResource(android.R.string.cancel)) } }
    ) }
    if (consent) AlertDialog(
        onDismissRequest = { consent = false },
        title = { Text(stringResource(R.string.nearby_title)) },
        text = { Text(stringResource(R.string.nearby_enable_explanation)) },
        confirmButton = { TextButton(onClick = { consent = false; onEnable() }) { Text(stringResource(R.string.nearby_enable)) } },
        dismissButton = { TextButton(onClick = { consent = false }) { Text(stringResource(android.R.string.cancel)) } }
    )
    if (configure) AlertDialog(
        onDismissRequest = { configure = false },
        title = { Text(stringResource(R.string.nearby_configure_network)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.nearby_network_help), style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(mapped, key = { it.id }) { card ->
                        TextButton(onClick = { selected = card; alias = card.network.takeIf { it != card.title }.orEmpty(); configure = false },
                            modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(card.title)
                                if (card.network != card.title) Text(card.network, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { configure = false }) { Text(stringResource(R.string.nearby_done)) } }
    )
    selected?.let { card ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(card.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.nearby_network_help), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(alias, { alias = it.take(100) }, singleLine = true,
                        label = { Text(stringResource(R.string.nearby_network_label)) })
                }
            },
            confirmButton = { TextButton(onClick = {
                val key = chainPreferenceKey(scope, card)
                val value = alias.trim()
                prefs.edit().apply {
                    if (value.isBlank()) remove(key) else putString(key, value)
                }.apply()
                revision++
                selected = null
            }, enabled = alias.isBlank() || networkKey(alias) != null) {
                Text(stringResource(R.string.nearby_save))
            } },
            dismissButton = { TextButton(onClick = { selected = null }) { Text(stringResource(R.string.nearby_done)) } }
        )
    }
}
