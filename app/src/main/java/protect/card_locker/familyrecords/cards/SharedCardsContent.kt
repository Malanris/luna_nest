package protect.card_locker.familyrecords.cards

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import android.content.SharedPreferences
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import protect.card_locker.cardlogo.BrandLogos
import protect.card_locker.cardlogo.FamilyLogoOverrides
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import protect.card_locker.LoyaltyCard
import protect.card_locker.R
import protect.card_locker.Utils
import protect.card_locker.showCardSortDialog
import protect.card_locker.databinding.LoyaltyCardLayoutBinding
import protect.card_locker.preferences.Settings
import protect.card_locker.familyrecords.*
import protect.card_locker.familytasks.SharedTaskScope
import protect.card_locker.nearby.*

@Composable
internal fun SharedCardsContent(records: List<FamilyRecord>, canWrite: Boolean,
    scope: SharedTaskScope, active: Boolean = true) {
    val rows = remember(records) { records.filter { it.kind == FamilyRecordKind.CARD } }
    val context = LocalContext.current
    val columns = Settings(context).preferredColumnCount.coerceAtLeast(1)
    val logoPreferences = remember(context) { BrandLogos.preferences(context) }
    var logoRevision by remember { mutableIntStateOf(0) }
    DisposableEffect(logoPreferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in setOf(BrandLogos.REVISION_KEY, BrandLogos.ENABLED_KEY, BrandLogos.SERVER_KEY, BrandLogos.WIKI_KEY)) logoRevision++
        }
        logoPreferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { logoPreferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // Keep the search query when returning from a card, but do not reopen the IME on tab switches.
    var requestFocus by remember { mutableStateOf(false) }
    fun closeSearch() {
        focusManager.clearFocus()
        keyboard?.hide()
        requestFocus = false
        searching = false
        query = ""
    }
    BackHandler(enabled = active && searching) { closeSearch() }
    LaunchedEffect(searching, requestFocus, active) {
        if (searching && requestFocus && active) {
            focusRequester.requestFocus()
            keyboard?.show()
            requestFocus = false
        }
    }
    val usage = remember(context, scope) { FamilyCardUsage(context, scope) }
    var revision by remember(usage) { mutableIntStateOf(0) }
    DisposableEffect(usage) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (usage.ownsKey(key)) revision++
        }
        usage.preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { usage.preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val nearbyScope = "${scope.server}\u0000${scope.accountId}\u0000${scope.familyId}"
    val nearbyCards = remember(rows) { rows.mapNotNull { row ->
        row.payload.optString("name").takeIf(String::isNotBlank)?.let { NearbyCard(row.id, it) }
    } }
    var nearbyFilter by rememberSaveable(nearbyScope) { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val nearby = rememberCardsNearby(nearbyCards, nearbyScope, active, refresh)
    val showDistance = rememberShowCardDistance()
    val reserveDistance = CardDistanceDisplay.reserveLine(nearby, showDistance)
    val distanceOrder = remember(usage, revision) { usage.isDistanceOrder() }
    val relevantIds = if (nearbyFilter) nearby.nearbyIds else emptySet()
    val relevantDistances = if (distanceOrder) nearby.distances else emptyMap()
    val matches = remember(rows, query, revision, nearbyFilter, relevantDistances, relevantIds, distanceOrder) {
        val filtered = rows.filter { it.payload.optString("name").contains(query.trim(), ignoreCase = true) &&
            (!nearbyFilter || it.id in nearby.nearbyIds) }
        val ordinary = orderFamilyCards(filtered, usage.getOrder(), usage.getDirection(), usage::stats)
        if (distanceOrder) sortByStoreDistance(ordinary, nearby.distances) { it.id } else ordinary
    }
    val gridState = rememberLazyGridState()
    val orderedIds = remember(matches) { matches.map { it.id } }
    val lastOrder = remember { arrayOf(emptyList<String>()) }
    val keepGridStart = lastOrder[0] != orderedIds &&
        gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0
    SideEffect {
        if (keepGridStart && orderedIds.isNotEmpty()) gridState.requestScrollToItem(0)
        lastOrder[0] = orderedIds
    }
    Column(Modifier.fillMaxSize().testTag("nest_family_cards_page")) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize()) {
                if (rows.isNotEmpty()) CardsNearbyControls(nearby, nearbyFilter, distanceOrder,
                    { nearbyFilter = it }, { refresh++ }, showDistance, { CardDistanceDisplay.setShown(context, it) })
                if (matches.isEmpty()) {
                    Text(stringResource(when {
                        nearbyFilter && rows.isNotEmpty() -> if (nearby.status == NearbyStatus.READY)
                            R.string.nearby_cards_empty_filter else R.string.nearby_cards_wait_filter
                        query.isBlank() -> R.string.shared_cards_empty
                        else -> R.string.noMatchingGiftCards
                    }))
                }
                LazyVerticalGrid(GridCells.Fixed(columns), state = gridState, modifier = Modifier.weight(1f).fillMaxWidth().testTag("nest_family_card_grid"),
                    contentPadding = PaddingValues(bottom = 76.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(matches, key = { it.id }) { row ->
                        val name = row.payload.optString("name")
                        var logo by remember(row.id, nearbyScope, name, logoRevision) { mutableStateOf<Bitmap?>(null) }
                        LaunchedEffect(row.id, nearbyScope, name, logoRevision, active) {
                            if (active && logo == null) logo = withContext(Dispatchers.IO) {
                                val app = context.applicationContext
                                FamilyLogoOverrides.bitmap(app, FamilyLogoOverrides.key(scope.server, scope.accountId, scope.familyId, row.id))
                                    ?: BrandLogos.cachedBitmap(app, name)
                            }
                        }
                        AndroidView(modifier = Modifier.fillMaxWidth(), factory = { ctx ->
                            LoyaltyCardLayoutBinding.inflate(LayoutInflater.from(ctx)).root
                        }, update = { view ->
                            val binding = LoyaltyCardLayoutBinding.bind(view)
                            val card = SharedLoyaltyCard.read(row.payload)
                            val visual = LoyaltyCard().apply { store = card.name }
                            binding.thumbnail.contentDescription = card.name
                            binding.selectedThumbnail.visibility = View.GONE
                            binding.star.visibility = View.GONE
                            binding.archivedIcon.visibility = View.GONE
                            binding.note.visibility = View.GONE
                            binding.balance.visibility = View.GONE
                            binding.validFrom.visibility = View.GONE
                            binding.expiry.visibility = View.GONE
                            binding.infoDivider.visibility = View.GONE
                            binding.cardId.visibility = View.GONE
                            val distanceLabel = if (reserveDistance) cardStoreDistanceLabel(context, nearby, row.id) else null
                            CardDistanceDisplay.bind(binding.nearbyDistance, distanceLabel, reserveDistance)
                            binding.store.visibility = if (row.pending || logo != null) View.VISIBLE else View.GONE
                            binding.store.text = if (row.pending && logo != null) card.name + " · " + context.getString(R.string.shared_cards_pending)
                                else if (row.pending) context.getString(R.string.shared_cards_pending) else card.name
                            Utils.setIconOrTextWithBackground(context, visual, logo,
                                binding.thumbnail, binding.thumbnailText, columns)
                            if (logo != null) binding.thumbnail.scaleType = ImageView.ScaleType.FIT_CENTER
                            view.setOnClickListener { context.startActivity(FamilyCardBridge.viewIntent(context, scope, row.id)) }
                        })
                    }
                }
            }
            if (canWrite) FloatingActionButton(
                onClick = { context.startActivity(FamilyCardBridge.addIntent(context, scope)) },
                modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 12.dp)
            ) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.shared_cards_add))
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().testTag("nest_family_card_search_bar"), horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically) {
            if (searching) OutlinedTextField(query, { query = it }, singleLine = true,
                modifier = Modifier.weight(1f).focusRequester(focusRequester).testTag("nest_family_card_search_input"),
                label = { Text(stringResource(R.string.action_search)) })
            IconButton(onClick = {
                if (searching) closeSearch()
                else { searching = true; requestFocus = true }
            }, modifier = Modifier.testTag("nest_family_card_search_toggle")) {
                Icon(if (searching) Icons.Filled.Close else Icons.Filled.Search,
                    contentDescription = stringResource(if (searching) android.R.string.cancel else R.string.action_search))
            }
            if (rows.isNotEmpty()) IconButton(onClick = {
                showCardSortDialog(context, familySortOptions, arrayOf(
                    context.getText(R.string.sort_by_name),
                    context.getText(R.string.nest_cards_sort_most_used),
                    context.getText(R.string.sort_by_most_recently_used),
                ), usage.getOrder(), usage.getDirection(), distanceSelected = distanceOrder,
                    onDistanceSort = usage::setDistanceOrder, onSort = usage::setOrder)
            }) {
                Icon(painterResource(R.drawable.ic_baseline_sort_24), contentDescription = stringResource(R.string.sort))
            }
        }
    }
}
