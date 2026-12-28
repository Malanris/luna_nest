package protect.card_locker.pantry

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.saveable.rememberSaveable
import protect.card_locker.shopping.shoppingStockAccent
import protect.card_locker.compose.nestQuickInputHeight
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import protect.card_locker.R
import protect.card_locker.shopping.ShoppingEntry
import java.math.BigDecimal
import java.util.UUID

internal data class PantryConnection(
    val snapshot: PantrySnapshot,
    val available: Boolean,
    val loading: Boolean,
    val needsUpgrade: Boolean = false,
    val setMinimum: (PantryItem, BigDecimal, (Boolean) -> Unit) -> Unit,
    val save: (PantryItem?, PantryMovement?, (Boolean) -> Unit) -> Unit
)

@Composable
internal fun rememberLocalPantry(): PantryConnection {
    val context = LocalContext.current.applicationContext
    val db = remember(context) { PantryDb.get(context) }
    val revision by db.revision.collectAsState()
    var snapshot by remember { mutableStateOf<PantrySnapshot?>(null) }
    var available by remember { mutableStateOf(true) }
    val jobs = rememberCoroutineScope()
    LaunchedEffect(db, revision) {
        try {
            snapshot = withContext(Dispatchers.IO) { db.snapshot() }
            available = true
        } catch (_: android.database.SQLException) { available = false }
    }
    return PantryConnection(snapshot ?: PantrySnapshot(emptyList(), emptyList()), available, snapshot == null && available,
        setMinimum = { item, minimum, done ->
            jobs.launch {
                val result = try {
                    withContext(Dispatchers.IO) { db.setMinimum(item.id, minimum); db.snapshot() }
                } catch (e: CancellationException) { throw e }
                catch (_: android.database.SQLException) { null }
                if (result != null) snapshot = result
                done(result != null)
            }
        }) { item, movement, done ->
        jobs.launch {
            val result = try {
                withContext(Dispatchers.IO) { db.save(item, movement); db.snapshot() }
            } catch (e: CancellationException) { throw e }
            catch (_: android.database.SQLException) { null }
            if (result != null) snapshot = result
            done(result != null)
        }
    }
}

private data class PantryDraft(val name: String, val quantity: String, val unit: String, val source: String? = null)
private val purchaseQuantity = Regex("^([0-9]{1,9}(?:[.,][0-9]{1,3})?)\\s*(.{0,24})$")

@Composable
internal fun PantryScreen(connection: PantryConnection, canWrite: Boolean, bought: List<ShoppingEntry>,
    family: Boolean, refill: (PantryItem, (Boolean) -> Unit) -> Unit, modifier: Modifier = Modifier) {
    val snapshot = connection.snapshot
    val stock = remember(snapshot) { snapshot.stock() }
    var query by rememberSaveable { mutableStateOf("") }
    val sections = remember(snapshot, query) { snapshot.stockSections(query) }
    val lowCount = remember(stock) { stock.count { it.low } }
    var minimumEditor by remember { mutableStateOf<PantryItem?>(null) }
    val ready = canWrite && connection.available && !connection.loading
    val eligible = bought.filter { it.bought && it.purchaseSource?.let { k -> !snapshot.containsPurchase(k) } == true }
    val unitDefault = stringResource(R.string.nest_pantry_default_unit)
    var draft by remember { mutableStateOf<PantryDraft?>(null) }
    var choose by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var addedToList by remember { mutableStateOf(false) }
    fun save(item: PantryItem?, movement: PantryMovement?, after: () -> Unit = {}) {
        if (!ready || busy) return
        busy = true
        error = false
        addedToList = false
        connection.save(item, movement) { ok ->
            busy = false
            error = !ok
            if (ok) after()
        }
    }
    Column(modifier.fillMaxSize().padding(horizontal = 12.dp).testTag("nest_pantry"),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (connection.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!connection.available) Text(stringResource(when {
            connection.needsUpgrade -> R.string.nest_pantry_server
            family -> R.string.nest_pantry_unavailable
            else -> R.string.nest_task_error
        }), color = MaterialTheme.colorScheme.error)
        if (error) Text(stringResource(R.string.nest_task_error), color = MaterialTheme.colorScheme.error)
        if (addedToList) Text(stringResource(R.string.nest_pantry_refill_done))
        if (canWrite) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = ready && !busy, onClick = {
                    error = false; draft = PantryDraft("", "1", unitDefault)
                }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.nest_pantry_add_short), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(enabled = ready && !busy && eligible.isNotEmpty(), onClick = { choose = true },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.nest_pantry_from_bought), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (stock.isNotEmpty()) {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().height(nestQuickInputHeight()).testTag("pantry_search"),
                singleLine = true, placeholder = { Text(stringResource(R.string.nest_pantry_search), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) ({ IconButton(onClick = { query = "" }) {
                    Icon(Icons.Filled.Close, stringResource(R.string.nest_pantry_clear_search))
                } }) else null, shape = RoundedCornerShape(14.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.nest_pantry_low_count, lowCount), color = MaterialTheme.colorScheme.tertiary,
                    style = MaterialTheme.typography.labelLarge)
                Text(stringResource(R.string.nest_pantry_available_count, stock.size - lowCount),
                    color = shoppingStockAccent(), style = MaterialTheme.typography.labelLarge)
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (stock.isEmpty() && connection.available && !connection.loading) item("empty") {
                Surface(Modifier.fillMaxWidth().padding(top = 12.dp), shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.ShoppingCart, contentDescription = null, modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.nest_pantry_empty_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.nest_pantry_empty_description), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
            if (stock.isNotEmpty() && sections.first.isEmpty() && sections.second.isEmpty()) item("no-matches") {
                Text(stringResource(R.string.nest_pantry_no_matches), Modifier.padding(12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            listOf(true to sections.first, false to sections.second).forEach { (low, rows) ->
                if (rows.isNotEmpty()) item("header-$low") {
                    Text(stringResource(if (low) R.string.nest_pantry_low_title else R.string.nest_pantry_available_title),
                        Modifier.padding(start = 4.dp, top = 6.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (low) MaterialTheme.colorScheme.tertiary else shoppingStockAccent())
                }
                items(rows, key = { it.item.id }) { row ->
                    val item = row.item
                    PantryStockRow(row, canWrite, ready && !busy,
                        onMinus = { save(null, pantryMovement(item.id, row.amount.min(BigDecimal.ONE).negate())) },
                        onPlus = { save(null, pantryMovement(item.id, BigDecimal.ONE)) },
                        onMinimum = { error = false; minimumEditor = item },
                        onRefill = {
                            busy = true; error = false; addedToList = false
                            refill(item) { ok -> busy = false; error = !ok; addedToList = ok }
                        })
                }
            }
        }
    }
    minimumEditor?.let { item ->
        // The latest record version is selected by the connection, and queued changes are not overwritten.
        var minimum by remember(item.id) { mutableStateOf(item.minimum.pantryText()) }
        val checked = pantryMinimum(minimum)
        AlertDialog(onDismissRequest = { if (!busy) minimumEditor = null },
            title = { Text(stringResource(R.string.nest_pantry_minimum)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.nest_pantry_minimum_hint, item.unit))
                    if (error) Text(stringResource(R.string.nest_task_error), color = MaterialTheme.colorScheme.error)
                    OutlinedTextField(minimum, { minimum = it.take(14) }, singleLine = true,
                        label = { Text(stringResource(R.string.nest_pantry_minimum)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = checked == null)
                }
            }, confirmButton = {
                Button(enabled = checked != null && ready && !busy, onClick = {
                    val amount = checked ?: return@Button
                    busy = true; error = false; addedToList = false
                    connection.setMinimum(item, amount) { ok ->
                        busy = false; error = !ok
                        if (ok) minimumEditor = null
                    }
                }) { Text(stringResource(R.string.nest_shopping_save)) }
            }, dismissButton = { TextButton(enabled = !busy, onClick = { minimumEditor = null }) {
                Text(stringResource(android.R.string.cancel))
            } })
    }
    if (choose) AlertDialog(
        onDismissRequest = { choose = false },
        title = { Text(stringResource(R.string.nest_pantry_from_bought)) },
        text = {
            Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                eligible.forEach { entry ->
                    TextButton(onClick = {
                        val parts = purchaseQuantity.matchEntire(entry.quantity.trim())
                        val quantity = parts?.groupValues?.get(1) ?: "1"
                        val unit = parts?.groupValues?.get(2)?.trim()?.takeIf { it.isNotBlank() } ?: unitDefault
                        choose = false
                        draft = PantryDraft(entry.name.take(120), quantity, unit, entry.purchaseSource)
                    }) { Text(listOf(entry.name, entry.quantity).filter { it.isNotBlank() }.joinToString(" · ")) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { choose = false }) { Text(stringResource(android.R.string.cancel)) } }
    )
    draft?.let { initial ->
        key(initial) {
            var name by remember { mutableStateOf(initial.name) }
            var qty by remember { mutableStateOf(initial.quantity) }
            var unit by remember { mutableStateOf(initial.unit) }
            val delta = pantryAmount(qty)?.takeIf { it.signum() >= 0 && (initial.source == null || it.signum() > 0) }
            val duplicate = initial.source?.let(snapshot::containsPurchase) == true
            val valid = name.isNotBlank() && unit.isNotBlank() && delta != null && !duplicate
            AlertDialog(onDismissRequest = { if (!busy) draft = null },
                title = { Text(stringResource(R.string.nest_pantry_add)) },
                text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(name, { name = it.take(120) },
                        label = { Text(stringResource(R.string.nest_pantry_name)) }, singleLine = true)
                    OutlinedTextField(qty, { qty = it.take(14) },
                        label = { Text(stringResource(R.string.nest_pantry_quantity)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = qty.isNotBlank() && delta == null)
                    OutlinedTextField(unit, { unit = it.take(24) },
                        label = { Text(stringResource(R.string.nest_pantry_unit)) }, singleLine = true)
                    if (duplicate) Text(stringResource(R.string.nest_pantry_already_copied))
                    if (error) Text(stringResource(R.string.nest_task_error), color = MaterialTheme.colorScheme.error)
                } },
                confirmButton = {
                    Button(enabled = valid && ready && !busy, onClick = {
                        val amount = delta ?: return@Button
                        val existing = stock.firstOrNull {
                            pantryIdentity(it.item.name, it.item.unit) == pantryIdentity(name, unit)
                        }?.item
                        val item = existing ?: PantryItem(UUID.randomUUID().toString(), name.trim(), unit.trim())
                        if (existing != null && amount.signum() == 0) draft = null
                        else save(item.takeIf { existing == null }, amount.takeIf { it.signum() != 0 }
                            ?.let { pantryMovement(item.id, it, initial.source) }) { draft = null }
                    }) { Text(stringResource(android.R.string.ok)) }
                },
                dismissButton = { TextButton(enabled = !busy, onClick = { draft = null }) {
                    Text(stringResource(android.R.string.cancel))
                } })
        }
    }
}

@Composable
private fun PantryStockRow(row: PantryStock, canWrite: Boolean, enabled: Boolean,
    onMinus: () -> Unit, onPlus: () -> Unit, onMinimum: () -> Unit, onRefill: () -> Unit) {
    val item = row.item
    val negative = row.amount.signum() < 0
    var menu by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(item.name, style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.nest_pantry_balance, row.amount.pantryText(), item.unit),
                        style = MaterialTheme.typography.titleMedium,
                        color = when { negative -> MaterialTheme.colorScheme.error
                            row.low -> MaterialTheme.colorScheme.tertiary
                            else -> shoppingStockAccent() })
                    if (item.minimum.signum() > 0) Text(stringResource(R.string.nest_pantry_minimum_value,
                        item.minimum.pantryText(), item.unit), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (canWrite) {
                    IconButton(enabled = enabled && row.amount.signum() > 0, onClick = onMinus,
                        modifier = Modifier.testTag("pantry_minus_${item.id}")) {
                        Icon(Icons.Filled.Remove, stringResource(R.string.nest_pantry_consume, item.name))
                    }
                    IconButton(enabled = enabled, onClick = onPlus, modifier = Modifier.testTag("pantry_plus_${item.id}")) {
                        Icon(Icons.Filled.Add, stringResource(R.string.nest_pantry_restock, item.name))
                    }
                    Box {
                        IconButton(enabled = enabled, onClick = { menu = true }) {
                            Icon(Icons.Filled.MoreVert, stringResource(R.string.nest_pantry_more))
                        }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.nest_pantry_minimum)) },
                                onClick = { menu = false; onMinimum() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.nest_pantry_refill)) },
                                onClick = { menu = false; onRefill() })
                        }
                    }
                }
            }
            if (negative) Text(stringResource(R.string.nest_pantry_discrepancy),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (row.low && canWrite) {
                TextButton(enabled = enabled, onClick = onRefill) {
                    Icon(Icons.Filled.ShoppingCart, contentDescription = null, modifier = Modifier.padding(end = 6.dp).size(18.dp))
                    Text(stringResource(R.string.nest_pantry_refill))
                }
            }
        }
    }
}
