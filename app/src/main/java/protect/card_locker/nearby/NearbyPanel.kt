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
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import protect.card_locker.family.normalizeNestServer
import protect.card_locker.R

@Composable
internal fun NearbySettingsPanel(
    cards: List<NearbyCard>, scope: String, enabled: Boolean, permission: Boolean,
    onEnable: () -> Unit, onDisable: () -> Unit, onAllowLocation: () -> Unit,
    familyServer: String? = null,
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(NEARBY_PREFS, Context.MODE_PRIVATE) }
    var revision by remember(scope) { mutableIntStateOf(0) }
    var consent by remember(scope) { mutableStateOf(false) }
    var configure by remember(scope) { mutableStateOf(false) }
    var selected by remember(scope) { mutableStateOf<NearbyCard?>(null) }
    var alias by remember(scope) { mutableStateOf("") }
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
    var serverOrigin by remember { mutableStateOf(prefs.getString(SERVER_ORIGIN, null)?.let(::normalizeNestServer)) }
    var serverSearch by remember { mutableStateOf(prefs.getBoolean(SERVER_SEARCH, false)) }
    var serverDialog by remember { mutableStateOf(false) }
    var serverInput by remember { mutableStateOf("") }
    var serverError by remember { mutableStateOf(false) }
    var catalogOpen by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf<List<ServerNearbyPack>?>(null) }
    var catalogLocation by remember { mutableStateOf<GeoPoint?>(null) }
    var catalogError by remember { mutableStateOf(false) }
    var catalogBusy by remember { mutableStateOf(false) }
    var catalogProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var catalogInstalled by remember { mutableIntStateOf(0) }
    var catalogQuery by remember { mutableStateOf("") }
    var catalogReload by remember { mutableIntStateOf(0) }
    var locating by remember { mutableStateOf(false) }
    var locationJob by remember { mutableStateOf<Job?>(null) }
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
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { packError = true }
                finally { busy = false }
            }
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) locationJob?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); locationJob?.cancel() }
    }
    val mapped = remember(cards, scope, revision) { mapNearbyCards(context, scope, cards) }

    // Catalog retrieval is an explicit action, independent of GPS. Determining the suggested
    // city is a separate user action below; no location polling in this settings screen.
    LaunchedEffect(catalogOpen, serverOrigin, catalogReload) {
        val origin = serverOrigin
        if (!catalogOpen || origin == null) return@LaunchedEffect
        catalogBusy = true; catalogError = false; catalogInstalled = 0
        try {
            catalog = withContext(Dispatchers.IO) { ServerNearbyPlaces(origin).catalog() }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { catalog = null; catalogError = true }
        finally { catalogBusy = false }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.nearby_title), Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    Switch(checked = enabled, onCheckedChange = {
                        if (it) consent = true else onDisable()
                    }, modifier = Modifier.testTag("nearby_enable"))
                }
                Text(stringResource(R.string.nearby_settings_summary), style = MaterialTheme.typography.bodyMedium)
                if (enabled && !permission) {
                    Text(stringResource(R.string.nearby_permission_needed), style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = onAllowLocation) { Text(stringResource(R.string.nearby_allow_location)) }
                    TextButton(onClick = {
                        runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}"))) }
                    }) { Text(stringResource(R.string.nearby_permission_settings)) }
                }
            }
        }
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { sources = true }) {
            Text(stringResource(R.string.nearby_sources))
        }
        if (cards.isNotEmpty()) OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { configure = true }) {
            Text(stringResource(R.string.nearby_configure_network))
        } else Text(stringResource(R.string.nearby_no_cards), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.nearby_map_attributions), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright"))) }
        }) { Text("© OpenStreetMap contributors") }
        TextButton(onClick = {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GeoapifyPlaces.ATTRIBUTION_URL))) }
        }) { Text("Powered by Geoapify") }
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
                            coroutineScope.launch { NearbyPlaces.clear() }
                        }, enabled = !busy)
                    }
                    HorizontalDivider()
                    Text(stringResource(R.string.nearby_server_title), style = MaterialTheme.typography.titleSmall)
                    Text(serverOrigin ?: stringResource(R.string.nearby_server_not_configured),
                        style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.nearby_server_search), Modifier.weight(1f))
                        Switch(checked = serverSearch && serverOrigin != null, onCheckedChange = {
                            serverSearch = it
                            prefs.edit().putBoolean(SERVER_SEARCH, it).apply()
                            coroutineScope.launch { NearbyPlaces.clear() }
                        }, enabled = !busy && !offlineOnly && serverOrigin != null)
                    }
                    TextButton(onClick = {
                        // A suggested origin must still be confirmed before any catalog request.
                        serverInput = serverOrigin ?: familyServer?.let(::normalizeNestServer)
                            ?: "https://nest.malanris.ru"
                        serverError = false; serverDialog = true
                    }, enabled = !busy) { Text(stringResource(R.string.nearby_server_settings)) }
                    if (serverOrigin != null) {
                        TextButton(onClick = {
                            catalog = null; catalogLocation = null; catalogQuery = ""; catalogError = false
                            sources = false; catalogOpen = true
                        }, enabled = !busy) { Text(stringResource(R.string.nearby_server_catalog)) }
                    }
                    HorizontalDivider()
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
                            reloadSources(); NearbyPlaces.clear()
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
    if (serverDialog) AlertDialog(
        onDismissRequest = { serverDialog = false },
        title = { Text(stringResource(R.string.nearby_server_settings)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.nearby_server_consent), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(serverInput, { serverInput = it.take(512); serverError = false },
                    singleLine = true, label = { Text(stringResource(R.string.nearby_server_url)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), isError = serverError)
                if (serverError) Text(stringResource(R.string.nearby_server_url_error), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(onClick = {
            val value = normalizeNestServer(serverInput)
            serverError = value == null
            if (value != null) {
                serverOrigin = value
                serverSearch = true
                prefs.edit().putString(SERVER_ORIGIN, value).putBoolean(SERVER_SEARCH, true).apply()
                serverDialog = false
                coroutineScope.launch { NearbyPlaces.clear() }
            }
        }) { Text(stringResource(R.string.nearby_save)) } },
        dismissButton = {
            Row {
                if (serverOrigin != null) TextButton(onClick = {
                    prefs.edit().remove(SERVER_ORIGIN).remove(SERVER_SEARCH).apply()
                    serverOrigin = null; serverSearch = false; serverDialog = false
                    coroutineScope.launch { NearbyPlaces.clear() }
                }) { Text(stringResource(R.string.nearby_server_remove)) }
                TextButton(onClick = { serverDialog = false }) { Text(stringResource(android.R.string.cancel)) }
            }
        }
    )
    if (catalogOpen) {
        val cities = remember(catalog, catalogLocation, catalogQuery) {
            val all = catalog.orEmpty()
            val suggested = suggestedNearbyCities(all, catalogLocation)
            all.groupBy { it.city }.entries
                .filter { it.key.contains(catalogQuery.trim(), ignoreCase = true) }
                .sortedWith(compareBy<Map.Entry<String, List<ServerNearbyPack>>> { it.key !in suggested }
                    .thenBy { it.key })
        }
        val suggested = remember(catalog, catalogLocation) { suggestedNearbyCities(catalog.orEmpty(), catalogLocation) }
        fun downloadCity(selected: List<ServerNearbyPack>) {
            val origin = serverOrigin ?: return
            coroutineScope.launch {
                catalogBusy = true; catalogError = false; catalogInstalled = 0
                catalogProgress = 0 to selected.size
                try {
                    selected.forEachIndexed { index, pack ->
                        catalogProgress = index to selected.size
                        withContext(Dispatchers.IO) {
                            val job = currentCoroutineContext()
                            ServerNearbyPlaces(origin).download(context.applicationContext, pack) { job.ensureActive() }
                        }
                        catalogInstalled++
                        catalogProgress = (index + 1) to selected.size
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { catalogError = true }
                finally {
                    catalogBusy = false; catalogProgress = null
                    // Each file is verified and installed independently. Do not lose earlier
                    // successes when one source fails. Old copies of failed files remain intact.
                    reloadSources()
                    NearbyPlaces.clear()
                }
            }
        }
        AlertDialog(
            onDismissRequest = { if (!catalogBusy && !locating) { catalogOpen = false; sources = true } },
            title = { Text(stringResource(R.string.nearby_server_catalog)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.nearby_catalog_help), style = MaterialTheme.typography.bodySmall)
                    if (catalogBusy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        val progress = catalogProgress
                        if (progress != null) Text(stringResource(R.string.nearby_catalog_progress, progress.first, progress.second))
                        else Text(stringResource(R.string.nearby_catalog_loading))
                    }
                    if (catalogInstalled > 0) Text(stringResource(R.string.nearby_catalog_installed, catalogInstalled))
                    if (catalogError) {
                        Text(stringResource(R.string.nearby_catalog_error), color = MaterialTheme.colorScheme.error)
                        if (catalog == null) TextButton(onClick = { catalogReload++ }, enabled = !catalogBusy) {
                            Text(stringResource(R.string.nearby_refresh))
                        }
                    }
                    if (catalog?.isEmpty() == true) Text(stringResource(R.string.nearby_catalog_empty))
                    if (catalog != null) TextButton(onClick = { catalogReload++ }, enabled = !catalogBusy && !locating) {
                        Text(stringResource(R.string.nearby_refresh))
                    }
                    if (!catalog.isNullOrEmpty()) {
                        OutlinedTextField(catalogQuery, { catalogQuery = it.take(120) },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.nearby_catalog_find_city)) })
                        if (permission) {
                            TextButton(onClick = {
                                locationJob = coroutineScope.launch {
                                    locating = true
                                    try {
                                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                            catalogLocation = currentFix(context.applicationContext)?.takeIf {
                                                it.point.valid && it.accuracyMeters.isFinite() && it.accuracyMeters in 0f..1800f
                                            }?.point
                                        }
                                    } catch (e: CancellationException) { throw e }
                                    catch (_: Exception) { catalogLocation = null }
                                    finally { locating = false }
                                }
                            }, enabled = !catalogBusy && !locating) {
                                Text(stringResource(if (locating) R.string.nearby_catalog_locating else R.string.nearby_catalog_locate))
                            }
                        } else {
                            TextButton(onClick = onAllowLocation, enabled = !catalogBusy) {
                                Text(stringResource(R.string.nearby_allow_location))
                            }
                        }
                        if (suggested.isEmpty()) Text(stringResource(R.string.nearby_catalog_no_city),
                            style = MaterialTheme.typography.bodySmall)
                        LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(cities, key = { it.key }) { city ->
                                val installed = city.value.all { entry -> packs.any(entry::matches) }
                                val totalKb = ((city.value.sumOf { it.sizeBytes } + 1023) / 1024).toInt()
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(city.key, style = MaterialTheme.typography.titleSmall)
                                    if (city.key in suggested) Text(stringResource(R.string.nearby_catalog_current_city),
                                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                                    city.value.forEach { entry ->
                                        Text("${entry.attribution} · ${entry.license}", style = MaterialTheme.typography.labelSmall)
                                    }
                                    Text(stringResource(R.string.nearby_catalog_size, city.value.size, totalKb),
                                        style = MaterialTheme.typography.bodySmall)
                                    if (installed) Text(stringResource(R.string.nearby_catalog_current_version),
                                        style = MaterialTheme.typography.labelSmall)
                                    OutlinedButton(onClick = { downloadCity(city.value) }, enabled = !catalogBusy) {
                                        Text(stringResource(if (installed) R.string.nearby_catalog_redownload else R.string.nearby_catalog_download))
                                    }
                                    HorizontalDivider()
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { catalogOpen = false; sources = true },
                enabled = !catalogBusy && !locating) { Text(stringResource(R.string.nearby_done)) } }
        )
    }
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
                if (ok) { apiKey = ""; keyDialog = false; reloadSources(); NearbyPlaces.clear() }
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
                reloadSources(); NearbyPlaces.clear()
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
