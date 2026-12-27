package protect.card_locker.nearby

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import protect.card_locker.R
import java.security.MessageDigest
import kotlin.math.roundToInt

internal const val NEARBY_PREFS = "nest_nearby_cards"
internal const val NEARBY_ENABLED = "enabled"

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
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(scope, enabled, permission, visible, refresh, cards.isNotEmpty(), lifecycle) {
        if (!enabled || !permission) {
            state = NearbyState()
            NearbyPlaces.clear()
        } else if (visible && cards.isNotEmpty()) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                try {
                    // One query when entering Home; a new cell may be checked while Home stays visible.
                    while (true) {
                        state = NearbyState(NearbyStatus.SEARCHING)
                        state = NearbyPlaces.find(context.applicationContext)
                        delay(5 * 60_000L)
                    }
                } finally { state = NearbyState() }
            }
        } else state = NearbyState()
    }
    val mapped = remember(cards, scope, revision) {
        cards.map { card ->
            card.copy(network = prefs.getString(chainPreferenceKey(scope, card), null)?.takeIf(String::isNotBlank) ?: card.title)
        }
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
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright"))) }
                }) { Text("© OpenStreetMap contributors", style = MaterialTheme.typography.labelSmall) }
            }
            if (cards.isNotEmpty()) TextButton(onClick = { configure = true }) {
                Text(stringResource(R.string.nearby_configure_network))
            }
        }
    }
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
