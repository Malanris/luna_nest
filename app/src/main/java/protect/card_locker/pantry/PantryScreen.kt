package protect.card_locker.pantry

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    return PantryConnection(snapshot ?: PantrySnapshot(emptyList(), emptyList()), available, snapshot == null && available) {
            item, movement, done ->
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
                }) { Text(stringResource(R.string.nest_pantry_add)) }
                if (eligible.isNotEmpty()) OutlinedButton(enabled = ready && !busy, onClick = { choose = true }) {
                    Text(stringResource(R.string.nest_pantry_from_bought))
                }
            }
        }
        if (stock.isEmpty() && !connection.loading) Text(stringResource(R.string.nest_pantry_empty))
        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(stock, key = { it.item.id }) { row ->
                val item = row.item
                val negative = row.amount.signum() < 0
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.name, style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(R.string.nest_pantry_balance, row.amount.pantryText(), item.unit),
                                    color = if (negative) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                            }
                            if (canWrite) {
                                IconButton(enabled = ready && !busy && row.amount.signum() > 0, onClick = {
                                    save(null, pantryMovement(item.id, row.amount.min(BigDecimal.ONE).negate()))
                                }, modifier = Modifier.testTag("pantry_minus_${item.id}")
                                    .pantryDescription(stringResource(R.string.nest_pantry_consume, item.name))) { Text("−") }
                                IconButton(enabled = ready && !busy, onClick = {
                                    save(null, pantryMovement(item.id, BigDecimal.ONE))
                                }, modifier = Modifier.testTag("pantry_plus_${item.id}")
                                    .pantryDescription(stringResource(R.string.nest_pantry_restock, item.name))) { Text("+") }
                            }
                        }
                        if (negative) Text(stringResource(R.string.nest_pantry_discrepancy),
                            color = MaterialTheme.colorScheme.error)
                        if (canWrite) TextButton(enabled = ready && !busy, onClick = {
                            busy = true; error = false; addedToList = false
                            refill(item) { ok -> busy = false; error = !ok; addedToList = ok }
                        }) { Text(stringResource(R.string.nest_pantry_refill)) }
                    }
                }
            }
        }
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

private fun Modifier.pantryDescription(text: String): Modifier = semantics { contentDescription = text }
