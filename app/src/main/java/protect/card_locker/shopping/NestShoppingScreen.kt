package protect.card_locker.shopping

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import protect.card_locker.R

private enum class ShoppingDialog {
    CREATE_LIST, RENAME_LIST, DELETE_LIST, ADD_ITEM, EDIT_ITEM, CLEAR_BOUGHT
}

@Composable
internal fun NestShoppingScreen(state: NestShoppingState, model: NestShoppingModel, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf(false) }
    var listsMenu by remember { mutableStateOf(false) }
    var dialog by rememberSaveable { mutableStateOf<ShoppingDialog?>(null) }
    var targetList by rememberSaveable { mutableLongStateOf(-1L) }
    var targetEntry by rememberSaveable { mutableLongStateOf(-1L) }
    val list = state.selected
    val entries = state.selectedEntries
    val pending = entries.filterNot { it.bought }
    val bought = entries.filter { it.bought }
    val shape = RoundedCornerShape(16.dp)

    fun open(action: ShoppingDialog, entry: ShoppingEntry? = null) {
        targetList = list?.id ?: -1L
        targetEntry = entry?.id ?: -1L
        dialog = action
    }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item("header") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.nest_shopping), style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(R.string.nest_shopping_local), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            if (state.error) {
                item("error") {
                    Card(shape = shape, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(stringResource(R.string.nest_shopping_error))
                            TextButton(onClick = { model.refresh() }) { Text(stringResource(R.string.nest_shopping_retry)) }
                        }
                    }
                }
            }

            if (state.loading) {
                item("loading") { CircularProgressIndicator(Modifier.padding(16.dp)) }
            } else if (list == null && !state.error) {
                item("empty-lists") {
                    Card(shape = shape, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(stringResource(R.string.nest_shopping_empty_title), style = MaterialTheme.typography.titleLarge)
                            Text(stringResource(R.string.nest_shopping_empty_description), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button(onClick = { open(ShoppingDialog.CREATE_LIST) }) {
                                Icon(Icons.Filled.Add, contentDescription = null)
                                Text(stringResource(R.string.nest_shopping_create), Modifier.padding(start = 6.dp))
                            }
                        }
                    }
                }
            } else if (list != null) {
                item("picker") {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.weight(1f)) {
                            OutlinedButton(onClick = { listsMenu = true }, modifier = Modifier.fillMaxWidth()) {
                                Text(list.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Icon(Icons.Filled.ArrowDropDown, stringResource(R.string.nest_shopping_pick_list))
                            }
                            DropdownMenu(expanded = listsMenu, onDismissRequest = { listsMenu = false }) {
                                state.data.lists.forEach { other ->
                                    DropdownMenuItem(text = { Text(other.name) }, onClick = {
                                        model.select(other.id)
                                        listsMenu = false
                                    })
                                }
                                DropdownMenuItem(text = { Text(stringResource(R.string.nest_shopping_create)) }, onClick = {
                                    listsMenu = false
                                    open(ShoppingDialog.CREATE_LIST)
                                })
                            }
                        }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Filled.MoreVert, stringResource(R.string.nest_shopping_manage))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.nest_shopping_rename)) }, onClick = {
                                    menu = false
                                    open(ShoppingDialog.RENAME_LIST)
                                })
                                DropdownMenuItem(
                                    enabled = bought.isNotEmpty(),
                                    text = { Text(stringResource(R.string.nest_shopping_clear)) },
                                    onClick = { menu = false; open(ShoppingDialog.CLEAR_BOUGHT) }
                                )
                                DropdownMenuItem(text = { Text(stringResource(R.string.nest_shopping_delete_list)) }, onClick = {
                                    menu = false
                                    open(ShoppingDialog.DELETE_LIST)
                                })
                            }
                        }
                    }
                }
                item("progress") {
                    Card(shape = shape, colors = CardDefaults.cardColors(
                        containerColor = Color(0xFF20372F),
                        contentColor = Color(0xFFE2F5E9)
                    )) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(stringResource(R.string.nest_shopping_progress, bought.size, entries.size),
                                style = MaterialTheme.typography.titleMedium)
                            LinearProgressIndicator(
                                progress = { if (entries.isEmpty()) 0f else bought.size.toFloat() / entries.size },
                                modifier = Modifier.fillMaxWidth(),
                                color = Color(0xFF9AD8B3), trackColor = Color(0xFF3A564A)
                            )
                        }
                    }
                }
                item("add-item") {
                    Button(onClick = { open(ShoppingDialog.ADD_ITEM) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Text(stringResource(R.string.nest_shopping_add_item), Modifier.padding(start = 6.dp))
                    }
                }
                if (entries.isEmpty()) {
                    item("empty-items") {
                        Text(stringResource(R.string.nest_shopping_no_items), Modifier.padding(vertical = 10.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                pending.groupBy { it.category }.entries.forEachIndexed { index, (category, group) ->
                    item("category-$index") {
                        Text(category.ifBlank { stringResource(R.string.nest_shopping_to_buy) },
                            style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                    }
                    items(group, key = { "item-${it.id}" }) { entry ->
                        ShoppingEntryRow(entry, { model.mark(entry, it) }, { open(ShoppingDialog.EDIT_ITEM, entry) })
                    }
                }
                if (bought.isNotEmpty()) {
                    item("bought-heading") {
                        Text(stringResource(R.string.nest_shopping_bought), style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(top = 8.dp))
                    }
                    items(bought, key = { "item-${it.id}" }) { entry ->
                        ShoppingEntryRow(entry, { model.mark(entry, it) }, { open(ShoppingDialog.EDIT_ITEM, entry) })
                    }
                }
            }
        }
    }

    val chosenList = state.data.lists.firstOrNull { it.id == targetList }
    val chosenEntry = state.data.entries.firstOrNull { it.id == targetEntry && it.listId == targetList }
    val dismiss = { dialog = null }
    when (dialog) {
        ShoppingDialog.CREATE_LIST -> ListNameDialog(R.string.nest_shopping_create, "", dismiss) {
            model.addList(it)
            dismiss()
        }
        ShoppingDialog.RENAME_LIST -> chosenList?.let { existing ->
            ListNameDialog(R.string.nest_shopping_rename, existing.name, dismiss) {
                model.rename(existing.id, it)
                dismiss()
            }
        }
        ShoppingDialog.DELETE_LIST -> chosenList?.let { existing ->
            ShoppingConfirmDialog(
                R.string.nest_shopping_delete_list, stringResource(R.string.nest_shopping_delete_confirm, existing.name), dismiss
            ) { model.removeList(existing.id); dismiss() }
        }
        ShoppingDialog.CLEAR_BOUGHT -> chosenList?.let { existing ->
            ShoppingConfirmDialog(
                R.string.nest_shopping_clear, stringResource(R.string.nest_shopping_clear_confirm, existing.name), dismiss
            ) { model.removeBought(existing.id); dismiss() }
        }
        ShoppingDialog.ADD_ITEM -> chosenList?.let { existing ->
            ShoppingItemDialog(null, dismiss, null) { name, quantity, category ->
                model.add(existing.id, name, quantity, category)
                dismiss()
            }
        }
        ShoppingDialog.EDIT_ITEM -> chosenEntry?.let { existing ->
            ShoppingItemDialog(existing, dismiss, { model.remove(existing); dismiss() }) { name, quantity, category ->
                model.edit(existing, name, quantity, category)
                dismiss()
            }
        }
        null -> Unit
    }
}

@Composable
private fun ShoppingEntryRow(entry: ShoppingEntry, onToggle: (Boolean) -> Unit, onEdit: () -> Unit) {
    Card(shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = entry.bought, onCheckedChange = onToggle,
                modifier = Modifier.semantics { contentDescription = entry.name })
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text(entry.name, style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (entry.bought) TextDecoration.LineThrough else TextDecoration.None)
                val details = listOf(entry.quantity, if (entry.bought) entry.category else "")
                    .filter { it.isNotBlank() }.joinToString(" · ")
                if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onEdit) {
                Icon(Icons.Filled.Edit, stringResource(R.string.nest_shopping_edit_item))
            }
        }
    }
}

@Composable
private fun ListNameDialog(@StringRes title: Int, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by rememberSaveable(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            OutlinedTextField(name, { name = it }, singleLine = true,
                label = { Text(stringResource(R.string.nest_shopping_list_name)) })
        },
        confirmButton = {
            TextButton(onClick = { if (name.isNotBlank()) onSave(name) }, enabled = name.isNotBlank()) {
                Text(stringResource(R.string.nest_shopping_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.nest_shopping_cancel)) } }
    )
}

@Composable
private fun ShoppingItemDialog(entry: ShoppingEntry?, onDismiss: () -> Unit, onDelete: (() -> Unit)?,
                               onSave: (String, String, String) -> Unit) {
    var name by rememberSaveable(entry?.id) { mutableStateOf(entry?.name.orEmpty()) }
    var quantity by rememberSaveable(entry?.id) { mutableStateOf(entry?.quantity.orEmpty()) }
    var category by rememberSaveable(entry?.id) { mutableStateOf(entry?.category.orEmpty()) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    if (confirmDelete && onDelete != null) {
        ShoppingConfirmDialog(R.string.nest_shopping_delete_item,
            stringResource(R.string.nest_shopping_delete_item_confirm, name), { confirmDelete = false }, onDelete)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (entry == null) R.string.nest_shopping_add_item else R.string.nest_shopping_edit_item)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.nest_shopping_item_name)) })
                OutlinedTextField(quantity, { quantity = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.nest_shopping_quantity)) })
                OutlinedTextField(category, { category = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.nest_shopping_category)) })
                if (onDelete != null) TextButton(onClick = { confirmDelete = true }) {
                    Text(stringResource(R.string.nest_shopping_delete_item), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (name.isNotBlank()) onSave(name, quantity, category) }, enabled = name.isNotBlank()) {
                Text(stringResource(R.string.nest_shopping_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.nest_shopping_cancel)) } }
    )
}

@Composable
private fun ShoppingConfirmDialog(@StringRes title: Int, question: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(question) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.nest_shopping_delete), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.nest_shopping_cancel)) } }
    )
}
