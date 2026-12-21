package protect.card_locker.familyrecords.shopping

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import protect.card_locker.R
import protect.card_locker.familyrecords.*
import protect.card_locker.shopping.ShoppingEntry

private val listKind = FamilyRecordKind.SHOPPING_LIST
private val itemKind = FamilyRecordKind.SHOPPING_ITEM

internal data class Product(val name: String, val qty: String = "", val category: String = "", val bought: Boolean = false,
    val purchaseCycle: String? = null) {
    fun json(list: String) = JSONObject().put("list", list).put("name", name.trim())
        .put("quantity", qty.trim()).put("category", category.trim()).put("bought", bought)
        .apply { if (bought && purchaseCycle != null) put("purchase_cycle", purchaseCycle) }
}
private fun FamilyRecord.product() = Product(payload.optString("name"), payload.optString("quantity"),
    payload.optString("category"), payload.optBoolean("bought"))
internal fun shoppingCopyWrites(name: String, rows: List<ShoppingEntry>, bulk: Boolean = false): List<FamilyRecordWrite> {
    require(name.isNotBlank() && (bulk || rows.size < 500))
    val list = FamilyRecordWrite(listKind, JSONObject().put("name", name))
    return listOf(list) + rows.map { FamilyRecordWrite(itemKind, Product(it.name, it.quantity, it.category, it.bought).json(list.id)) }
}

@Composable
internal fun SharedShoppingContent(records: List<FamilyRecord>, canWrite: Boolean,
    submit: (List<FamilyRecordWrite>, (Boolean) -> Unit) -> Unit) {
    val lists = records.filter { it.kind == listKind }.sortedBy { it.payload.optString("name") }
    var selected by remember { mutableStateOf<String?>(null) }
    val list = lists.firstOrNull { it.id == selected } ?: lists.firstOrNull()
    val listId = list?.id
    val products = records.filter { it.kind == itemKind && it.payload.optString("list") == listId }
    var name by remember(listId) { mutableStateOf("") }
    var qty by remember(listId) { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var listEditor by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<FamilyRecord?>(null) }
    var productEditor by remember { mutableStateOf<FamilyRecord?>(null) }
    var removing by remember { mutableStateOf<FamilyRecord?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun write(batch: List<FamilyRecordWrite>, after: () -> Unit = {}) {
        if (busy || !canWrite || batch.isEmpty()) return
        busy = true; failed = false
        submit(batch) { ok -> busy = false; failed = !ok; if (ok) after() }
    }
    fun quickAdd() {
        if (listId == null || list?.pending != false || name.isBlank()) return
        write(listOf(FamilyRecordWrite(itemKind, Product(name, qty).json(listId)))) { name = ""; qty = "" }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick = { menu = true }, enabled = lists.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                    Text(list?.payload?.optString("name") ?: stringResource(R.string.nest_shared_shop_empty))
                }
                DropdownMenu(menu, { menu = false }) {
                    lists.forEach { row -> DropdownMenuItem(text = { Text(row.payload.optString("name")) },
                        onClick = { selected = row.id; menu = false }) }
                }
            }
            if (canWrite) TextButton(onClick = { rename = null; listEditor = true }) { Text(stringResource(R.string.nest_shared_shop_new_list)) }
        }
        if (canWrite && list != null && !list.pending) Row {
            TextButton(onClick = { rename = list; listEditor = true }) { Text(stringResource(R.string.nest_shared_shop_edit)) }
            TextButton(onClick = { removing = list }) { Text(stringResource(R.string.nest_shared_shop_delete)) }
        }
        if (canWrite && listId != null) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(name, { name = it.take(160) }, Modifier.weight(1f), singleLine = true,
                label = { Text(stringResource(R.string.nest_shared_shop_product)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { quickAdd() }))
            OutlinedTextField(qty, { qty = it.take(40) }, Modifier.width(78.dp), singleLine = true,
                label = { Text(stringResource(R.string.nest_shared_shop_qty)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { quickAdd() }))
            TextButton(enabled = !busy && list?.pending == false && name.isNotBlank(), onClick = ::quickAdd) { Text("+") }
        }
        if (failed) Text(stringResource(R.string.nest_shared_shop_failed), color = MaterialTheme.colorScheme.error)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            for (bought in listOf(false, true)) {
                item { Text(stringResource(if (bought) R.string.nest_shared_shop_bought else R.string.nest_shared_shop_needed),
                    style = MaterialTheme.typography.titleMedium) }
                items(products.filter { it.product().bought == bought }.sortedBy { it.product().name }, key = { it.id }) { row ->
                    val p = row.product()
                    Card(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Checkbox(p.bought, { checked ->
                                if (listId != null) write(listOf(FamilyRecordWrite(itemKind, p.copy(bought = checked).json(listId), row.id, row.version)))
                            }, enabled = canWrite && !row.pending && !busy)
                            Column(Modifier.weight(1f)) {
                                Text(listOf(p.name, p.qty).filter(String::isNotEmpty).joinToString(" · "))
                                if (p.category.isNotBlank()) Text(p.category, style = MaterialTheme.typography.bodySmall)
                                if (row.pending) Text(stringResource(R.string.nest_shared_shop_pending), style = MaterialTheme.typography.bodySmall)
                            }
                            if (canWrite && !row.pending) TextButton(onClick = { productEditor = row }) { Text(stringResource(R.string.nest_shared_shop_edit)) }
                        }
                    }
                }
            }
        }
    }
    if (listEditor && canWrite) {
        val old = rename
        var title by remember(old?.id) { mutableStateOf(old?.payload?.optString("name").orEmpty()) }
        AlertDialog(onDismissRequest = { if (!busy) listEditor = false }, title = {
            Text(stringResource(if (old == null) R.string.nest_shared_shop_new_list else R.string.nest_shared_shop_rename))
        }, text = { OutlinedTextField(title, { title = it.take(120) }, label = { Text(stringResource(R.string.nest_shared_shop_list_name)) }) },
            confirmButton = { TextButton(enabled = title.isNotBlank() && !busy, onClick = {
                val json = JSONObject().put("name", title.trim())
                val w = if (old == null) FamilyRecordWrite(listKind, json) else FamilyRecordWrite(listKind, json, old.id, old.version)
                write(listOf(w)) { selected = w.id; listEditor = false }
            }) { Text(stringResource(R.string.nest_shopping_save)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { listEditor = false }) { Text(stringResource(android.R.string.cancel)) } })
    }
    productEditor?.takeIf { canWrite && listId != null }?.let { row ->
        var draft by remember(row.id) { mutableStateOf(row.product()) }
        AlertDialog(onDismissRequest = { if (!busy) productEditor = null }, title = { Text(stringResource(R.string.nest_shared_shop_edit)) },
            text = { Column {
                OutlinedTextField(draft.name, { draft = draft.copy(name = it.take(160)) }, label = { Text(stringResource(R.string.nest_shared_shop_product)) })
                OutlinedTextField(draft.qty, { draft = draft.copy(qty = it.take(40)) }, label = { Text(stringResource(R.string.nest_shared_shop_qty)) })
                OutlinedTextField(draft.category, { draft = draft.copy(category = it.take(80)) }, label = { Text(stringResource(R.string.nest_shared_shop_category)) })
                TextButton(onClick = { productEditor = null; removing = row }) { Text(stringResource(R.string.nest_shared_shop_delete)) }
            } }, confirmButton = { TextButton(enabled = !busy && draft.name.isNotBlank(), onClick = {
                write(listOf(FamilyRecordWrite(itemKind, draft.json(checkNotNull(listId)), row.id, row.version))) { productEditor = null }
            }) { Text(stringResource(R.string.nest_shopping_save)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { productEditor = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
    removing?.takeIf { canWrite }?.let { row ->
        AlertDialog(onDismissRequest = { if (!busy) removing = null }, title = { Text(stringResource(R.string.nest_shared_shop_delete)) },
            text = { Text(stringResource(if (row.kind == listKind) R.string.nest_shared_shop_delete_list_confirm
                else R.string.nest_shared_shop_delete_item_confirm, row.payload.optString("name"))) },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                write(listOf(FamilyRecordWrite(row.kind, JSONObject(), row.id, row.version, true))) { removing = null }
            }) { Text(stringResource(R.string.nest_shared_shop_delete)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { removing = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
}
