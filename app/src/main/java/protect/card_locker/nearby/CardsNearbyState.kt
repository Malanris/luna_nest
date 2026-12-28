package protect.card_locker.nearby

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Info
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import protect.card_locker.R
import kotlin.math.roundToInt

/** UI-only result: no exact location or card details in a persistent preference or server request. */
internal data class CardsNearbyState(
    val enabled: Boolean = false,
    val permission: Boolean = false,
    val status: NearbyStatus = NearbyStatus.IDLE,
    val distances: Map<String, Double> = emptyMap(),
    val nearbyIds: Set<String> = emptySet(),
    val source: NearbySource? = null,
    val attributions: List<String> = emptyList(),
    val truncated: Boolean = false,
    val searchedIds: Set<String> = emptySet(),
)

/** Only membership or relative rank can change the card cursor. Raw metre/status changes cannot. */
internal data class NearbyQueryKey(val filteredIds: Set<Int>?, val rankedIds: List<Int>)
internal fun nearbyQueryKey(state: CardsNearbyState, filtered: Boolean, distanceOrder: Boolean): NearbyQueryKey =
    NearbyQueryKey(if (filtered) state.nearbyIds.mapNotNull(String::toIntOrNull).toSet() else null,
        if (distanceOrder) state.distances.entries.sortedWith(compareBy<Map.Entry<String, Double>> { it.value }
            .thenBy { it.key }).mapNotNull { it.key.toIntOrNull() } else emptyList())

/** Accuracy is approximate and no walking route is calculated. Unknown distance has no label. */
internal fun cardStoreDistanceMeters(distance: Double): Int =
    ((distance / 100).roundToInt() * 100).coerceAtLeast(100)

/** Not found within the search radius is not a measured distance; only show after a successful search. */
internal fun cardStoreDistanceLabel(context: Context, state: CardsNearbyState, id: String): String? {
    if (state.status != NearbyStatus.READY) return null
    val known = state.distances[id]?.takeIf { it.isFinite() && it in 0.0..2000.0 }
    return if (known != null) context.getString(R.string.nearby_distance_compact, cardStoreDistanceMeters(known))
        else if (id in state.searchedIds) context.getString(R.string.nearby_distance_outside_radius)
        else null
}

/** A stable sort: known nearest distances first, unknowns retain their ordinary card order. */
internal fun <T> sortByStoreDistance(rows: List<T>, distances: Map<String, Double>, id: (T) -> String): List<T> =
    rows.sortedBy { row -> distances[id(row)]?.takeIf { it.isFinite() && it >= 0.0 } ?: Double.POSITIVE_INFINITY }

/** Query while the visible cards page is resumed. Leaving it discards all location and distance state. */
@Composable
internal fun rememberCardsNearby(cards: List<NearbyCard>, scope: String, visible: Boolean,
    refresh: Int): CardsNearbyState {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val prefs = remember(context) { context.getSharedPreferences(NEARBY_PREFS, Context.MODE_PRIVATE) }
    var revision by remember(scope) { mutableIntStateOf(0) }
    DisposableEffect(prefs, lifecycle) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in setOf(NEARBY_ENABLED, OFFLINE_ONLY, SERVER_ORIGIN, SERVER_SEARCH) || key.startsWith("chain_")) revision++
        }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            lifecycle.removeObserver(observer)
        }
    }
    val settings = remember(context, revision) { nearbySearchSettings(context) }
    val permitted = remember(context, revision, refresh) { hasNearbyPermission(context) }
    // Distinguish an explicit refresh click from periodic or lifecycle-driven queries.
    var lastCompletedRefresh by remember(scope) { mutableIntStateOf(refresh) }

    var state by remember(scope, settings, permitted, cards, revision, visible, refresh) {
        mutableStateOf(CardsNearbyState(settings.enabled, permitted))
    }
    LaunchedEffect(scope, settings, permitted, cards, revision, visible, refresh, lifecycle) {
        val initial = CardsNearbyState(settings.enabled, permitted)
        if (!visible || !settings.enabled || !permitted || cards.isEmpty()) {
            state = initial
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                while (true) {
                    // Mapping aliases and hashing card IDs are unnecessary on the UI thread.
                    val mapped = withContext(Dispatchers.Default) { mapNearbyCards(context, scope, cards) }
                    if (state.status != NearbyStatus.READY) state = initial.copy(status = NearbyStatus.SEARCHING)
                    val found = NearbyPlaces.find(context, settings.offlineOnly, mapped, settings.serverOrigin,
                        includeAllWithinRadius = true, forceRefresh = refresh != lastCompletedRefresh)
                    lastCompletedRefresh = refresh
                    val fix = found.fix
                    val (matches, distances) = withContext(Dispatchers.Default) {
                        val distances = if (found.status == NearbyStatus.READY)
                            distancesToNearbyStores(mapped, fix, found.places) else emptyMap()
                        val range = ((fix?.accuracyMeters ?: 0f) + 350.0).coerceIn(500.0, 1800.0)
                        distances.filterValues { it <= range }.keys.toSet() to distances
                    }
                    val attribution = when (found.source) {
                        NearbySource.OFFLINE -> found.packs.map { "${it.region} · ${it.attribution} · ${it.license}" }
                        NearbySource.SERVER -> found.attributions
                        NearbySource.GEOAPIFY -> listOf("Powered by Geoapify • © OpenStreetMap contributors",
                            "https://www.geoapify.com/attribution/", "https://www.openstreetmap.org/copyright")
                        NearbySource.OVERPASS -> listOf("© OpenStreetMap contributors · https://www.openstreetmap.org/copyright")
                        null -> emptyList()
                    }
                    state = initial.copy(status = found.status, distances = distances,
                        nearbyIds = matches, source = found.source, attributions = attribution, truncated = found.truncated,
                        searchedIds = if (found.status == NearbyStatus.READY) mapped.filter { networkKey(it.network) != null }
                            .map { it.id }.toSet() else emptySet())
                    delay(5 * 60_000L)
                }
            } finally { state = initial }
        }
    }
    return state
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CardsNearbyControls(state: CardsNearbyState, filtered: Boolean, distanceOrder: Boolean,
    onFilter: (Boolean) -> Unit, onRefresh: () -> Unit, showDistance: Boolean,
    onShowDistance: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    // Permission dialog may return without a full activity lifecycle transition on some Android versions.
    val allowLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        onRefresh()
    }
    var attributionOpen by remember { mutableStateOf(false) }
    val active = filtered || distanceOrder
    val status = when {
        !state.enabled && active -> R.string.nearby_cards_enable_in_settings
        state.enabled && !state.permission -> R.string.nearby_permission_needed
        state.status == NearbyStatus.SEARCHING -> R.string.nearby_searching
        state.status == NearbyStatus.NO_LOCATION -> R.string.nearby_no_location
        state.status == NearbyStatus.IMPRECISE -> R.string.nearby_imprecise
        state.status == NearbyStatus.UNAVAILABLE -> R.string.nearby_unavailable
        state.status == NearbyStatus.NO_OFFLINE_PACK -> R.string.nearby_no_offline_pack
        state.status == NearbyStatus.READY && filtered && state.nearbyIds.isEmpty() -> R.string.nearby_no_matches
        state.status == NearbyStatus.READY && distanceOrder && state.distances.isEmpty() -> R.string.nearby_no_matches
        state.truncated -> R.string.nearby_cards_partial
        else -> null
    }
    val distanceToggleLabel = stringResource(R.string.nearby_cards_show_distance)
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.Center) {
            FilterChip(selected = filtered, onClick = { onFilter(!filtered) },
                label = { Text(stringResource(R.string.nearby_cards_filter)) },
                modifier = Modifier.testTag("nearby_cards_filter"))
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onRefresh, enabled = state.enabled && state.permission && state.status != NearbyStatus.SEARCHING) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.nearby_refresh))
                }
                IconButton(onClick = { attributionOpen = true }) {
                    Icon(Icons.Filled.Info, contentDescription = stringResource(R.string.nearby_cards_attribution))
                }
                Checkbox(checked = showDistance, onCheckedChange = onShowDistance,
                    modifier = Modifier.testTag("nearby_cards_show_distance").semantics {
                        contentDescription = distanceToggleLabel
                    })
            }
        }
        if (state.enabled && state.permission) {
            // Reserve the same one-line status area before and after results arrive.
            Text(status?.let { stringResource(it) }.orEmpty(), minLines = 1, maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (status != null) {
            Text(stringResource(status), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (state.enabled && !state.permission) TextButton(onClick = {
            allowLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }) { Text(stringResource(R.string.nearby_allow_location)) }
    }
    if (attributionOpen) AlertDialog(onDismissRequest = { attributionOpen = false },
        title = { Text(stringResource(R.string.nearby_cards_attribution)) },
        text = { Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.nearby_cards_distance_hint))
            Text(stringResource(R.string.nearby_cards_show_distance_hint))
            if (status != null) Text(stringResource(status))
            if (state.truncated && status != R.string.nearby_cards_partial) Text(stringResource(R.string.nearby_cards_partial))
            if (state.source == NearbySource.OFFLINE) Text(stringResource(R.string.nearby_local_source))
            if (state.source == NearbySource.SERVER) Text(stringResource(R.string.nearby_server_source))
            state.attributions.distinct().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        } }, confirmButton = { TextButton(onClick = { attributionOpen = false }) { Text(stringResource(R.string.nearby_done)) } })
}
