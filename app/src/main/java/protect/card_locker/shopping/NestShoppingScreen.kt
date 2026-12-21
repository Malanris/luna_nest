package protect.card_locker.shopping

import android.graphics.Rect
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import protect.card_locker.R
import protect.card_locker.pantry.PantryConnection
import protect.card_locker.pantry.PantryScreen
import protect.card_locker.pantry.rememberLocalPantry

private enum class ShoppingDialog { CREATE_LIST, RENAME_LIST, DELETE_LIST, EDIT_ITEM, CLEAR_BOUGHT }

@Composable
internal fun NestShoppingScreen(
    state: NestShoppingState, model: NestShoppingActions, active: Boolean, hinge: Rect?,
    modifier: Modifier = Modifier, canEdit: Boolean = true, familyPantry: PantryConnection? = null
) {
    var pantryOpen by rememberSaveable { mutableStateOf(false) }
    val defaultName = stringResource(R.string.nest_shopping_default_list)
    Column(modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = if (pantryOpen) 1 else 0) {
            Tab(selected = !pantryOpen, onClick = { pantryOpen = false },
                text = { Text(stringResource(R.string.nest_pantry_shopping_tab)) })
            Tab(selected = pantryOpen, onClick = { pantryOpen = true },
                text = { Text(stringResource(R.string.nest_pantry_tab)) })
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (pantryOpen) {
                BackHandler(enabled = active) { pantryOpen = false }
                val pantry = familyPantry ?: rememberLocalPantry()
                PantryScreen(pantry, canEdit, state.selectedEntries.filter { it.bought }, familyPantry != null,
                    refill = { item, done ->
                        val quantity = "1 ${item.unit}"
                        if (state.selectedEntries.any {
                            !it.bought && it.name.equals(item.name, ignoreCase = true) && it.quantity == quantity
                        }) done(true) else model.addQuick(state.selectedId, defaultName, item.name, quantity, done)
                    })
            } else NestShoppingListContent(state, model, active, hinge, canEdit = canEdit)
        }
    }
}

@Composable
private fun NestShoppingListContent(
    state: NestShoppingState, model: NestShoppingActions, active: Boolean, hinge: Rect?,
    modifier: Modifier = Modifier, canEdit: Boolean = true
) {
    var menu by remember { mutableStateOf(false) }
    var listsMenu by remember { mutableStateOf(false) }
    var drawer by rememberSaveable { mutableStateOf(false) }
    var dialog by rememberSaveable { mutableStateOf<ShoppingDialog?>(null) }
    var targetList by rememberSaveable { mutableLongStateOf(-1L) }
    var targetEntry by rememberSaveable { mutableLongStateOf(-1L) }
    val list = state.selected
    val entries = state.selectedEntries
    val pending = remember(entries) { entries.filterNot { it.bought }.asReversed() }
    val bought = remember(entries) { entries.filter { it.bought }.asReversed() }
    val preferences = rememberShoppingLayoutPreferences()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val defaultName = stringResource(R.string.nest_shopping_default_list)

    fun open(action: ShoppingDialog, entry: ShoppingEntry? = null) {
        targetList = list?.id ?: -1L
        targetEntry = entry?.id ?: -1L
        dialog = action
    }

    val gutter = 12.dp
    Column(modifier.fillMaxSize().padding(horizontal = gutter)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { listsMenu = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(list?.name ?: defaultName, modifier = Modifier.weight(1f), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
                    Icon(Icons.Filled.ArrowDropDown, stringResource(R.string.nest_shopping_pick_list))
                }
                DropdownMenu(expanded = listsMenu, onDismissRequest = { listsMenu = false }) {
                    state.data.lists.forEach { other ->
                        DropdownMenuItem(text = { Text(other.name) }, onClick = {
                            model.select(other.id)
                            drawer = false
                            listsMenu = false
                        })
                    }
                    if (canEdit) DropdownMenuItem(text = { Text(stringResource(R.string.nest_shopping_create)) }, onClick = {
                        listsMenu = false
                        open(ShoppingDialog.CREATE_LIST)
                    })
                }
            }
            if (list != null && canEdit) {
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Filled.MoreVert, stringResource(R.string.nest_shopping_manage))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.nest_shopping_rename)) }, onClick = {
                            menu = false
                            open(ShoppingDialog.RENAME_LIST)
                        })
                        DropdownMenuItem(enabled = bought.isNotEmpty(),
                            text = { Text(stringResource(R.string.nest_shopping_clear)) }, onClick = {
                                menu = false
                                open(ShoppingDialog.CLEAR_BOUGHT)
                            })
                        DropdownMenuItem(text = { Text(stringResource(R.string.nest_shopping_delete_list)) }, onClick = {
                            menu = false
                            open(ShoppingDialog.DELETE_LIST)
                        })
                    }
                }
            }
        }

        if (canEdit) ShoppingQuickInput(enabled = !state.loading && !state.error) { name, quantity, onFinished ->
            model.addQuick(list?.id, defaultName, name, quantity, onFinished)
        }

        if (state.error) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.nest_shopping_error), Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { model.refresh() }) { Text(stringResource(R.string.nest_shopping_retry)) }
            }
        }
        if (state.loading) {
            CircularProgressIndicator(Modifier.padding(12.dp).size(28.dp))
        } else {
            Spacer(Modifier.height(8.dp))
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val contentWidth = maxWidth
                var originX by remember { mutableFloatStateOf(0f) }
                val density = LocalDensity.current
                val leftWidth = hinge?.let { with(density) { (it.left - originX).toDp() } }
                val hingeWidth = hinge?.let { with(density) { it.width().toDp() } } ?: 0.dp
                val separates = leftWidth != null && leftWidth >= 220.dp &&
                    contentWidth - leftWidth - hingeWidth >= 220.dp
                val layout = shoppingLayout((contentWidth + gutter * 2).value, preferences.compact, preferences.swap, separates)
                val side = layout == ShoppingLayout.SLIDE_LEFT || layout == ShoppingLayout.SLIDE_RIGHT
                val slidesLeft = layout == ShoppingLayout.SLIDE_LEFT
                val drawerOpen = side && drawer && active
                BackHandler(enabled = drawerOpen) { drawer = false }
                val openDrawer = {
                    focus.clearFocus()
                    keyboard?.hide()
                    drawer = true
                }
                key(list?.id) {
                    val pendingScroll = rememberLazyListState()
                    val boughtScroll = rememberLazyListState()
                    val toBuyPane: @Composable (Modifier) -> Unit = { paneModifier ->
                        ShoppingPane(
                            pending, boughtPane = false, nothingPurchased = bought.isEmpty(),
                            scroll = pendingScroll, modifier = paneModifier,
                            boughtCountAction = if (side) bought.size else null, onOpenBought = openDrawer,
                            onToggle = { if (canEdit) model.mark(it, true) }, onEdit = { if (canEdit) open(ShoppingDialog.EDIT_ITEM, it) }
                        )
                    }
                    val boughtPane: @Composable (Modifier, Boolean) -> Unit = { paneModifier, close ->
                        ShoppingPane(
                            bought, boughtPane = true, nothingPurchased = bought.isEmpty(),
                            scroll = boughtScroll, modifier = paneModifier,
                            onClose = if (close) ({ drawer = false }) else null,
                            onToggle = { if (canEdit) model.mark(it, false) }, onEdit = { if (canEdit) open(ShoppingDialog.EDIT_ITEM, it) }
                        )
                    }
                    // Measure against the window only here. The pane split aligns with a physical hinge.
                    Box(Modifier.fillMaxSize().onGloballyPositioned {
                        if (hinge != null) originX = it.positionInWindow().x
                    }) {
                        when (layout) {
                            ShoppingLayout.BOUGHT_LEFT, ShoppingLayout.BOUGHT_RIGHT -> {
                                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                                Row(Modifier.fillMaxSize()) {
                                    val gap = if (separates) maxOf(hingeWidth, 10.dp) else 12.dp
                                    val leftPaneWidth = leftWidth?.minus((gap - hingeWidth) / 2)
                                    val firstWidth = if (rtl && leftPaneWidth != null) contentWidth - leftPaneWidth - gap else leftPaneWidth
                                    val first = if (separates && firstWidth != null) Modifier.width(firstWidth) else Modifier.weight(1f)
                                    val second = Modifier.weight(1f)
                                    val boughtFirst = (layout == ShoppingLayout.BOUGHT_LEFT) != rtl
                                    if (boughtFirst) boughtPane(first.fillMaxHeight(), false) else toBuyPane(first.fillMaxHeight())
                                    Spacer(Modifier.width(gap))
                                    if (boughtFirst) toBuyPane(second.fillMaxHeight()) else boughtPane(second.fillMaxHeight(), false)
                                }
                            }
                            ShoppingLayout.STACKED -> Column(Modifier.fillMaxSize()) {
                                toBuyPane(Modifier.weight(1f))
                                Spacer(Modifier.height(8.dp))
                                boughtPane(Modifier.weight(1f), false)
                            }
                            else -> {
                                val openLatest by rememberUpdatedState(openDrawer)
                                val closeLatest by rememberUpdatedState { drawer = false }
                                val swipe = Modifier.pointerInput(slidesLeft, drawerOpen) {
                                    val threshold = 64.dp.toPx()
                                    var delta = 0f
                                    detectHorizontalDragGestures(
                                        onDragStart = { delta = 0f },
                                        onHorizontalDrag = { change, amount -> change.consume(); delta += amount },
                                        onDragEnd = {
                                            val signed = if (slidesLeft) delta else -delta
                                            if (!drawerOpen && signed > threshold) openLatest()
                                            if (drawerOpen && signed < -threshold) closeLatest()
                                        }
                                    )
                                }
                                toBuyPane(Modifier.fillMaxSize().then(if (drawerOpen)
                                    Modifier.semantics { hideFromAccessibility() } else swipe))
                                if (drawerOpen) {
                                    val closeLabel = stringResource(R.string.nest_shopping_close_bought)
                                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .46f))
                                        .clickable(onClick = { drawer = false })
                                        .semantics { contentDescription = closeLabel })
                                }
                                val anchor = if (slidesLeft) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight
                                val direction = if (slidesLeft) -1 else 1
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = drawerOpen, modifier = Modifier.align(anchor),
                                    enter = slideInHorizontally { direction * it }, exit = slideOutHorizontally { direction * it }
                                ) {
                                    Surface(
                                        Modifier.fillMaxHeight().fillMaxWidth(.78f).then(swipe)
                                            .pointerInput(Unit) { detectTapGestures {} },
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        shadowElevation = 6.dp
                                    ) {
                                        boughtPane(Modifier.fillMaxSize().padding(horizontal = 8.dp), true)
                                    }
                                }
                            }
                        }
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
            drawer = false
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
            ) { model.removeList(existing.id); drawer = false; dismiss() }
        }
        ShoppingDialog.CLEAR_BOUGHT -> chosenList?.let { existing ->
            ShoppingConfirmDialog(
                R.string.nest_shopping_clear, stringResource(R.string.nest_shopping_clear_confirm, existing.name), dismiss
            ) { model.removeBought(existing.id); dismiss() }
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
internal fun ShoppingQuickInput(
    enabled: Boolean,
    onAdd: (String, String, (Boolean) -> Unit) -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var quantity by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val productFocus = remember { FocusRequester() }

    fun submit(fromKeyboard: Boolean) {
        if (!enabled || name.isBlank() || saving) return
        val enteredName = name
        val enteredQuantity = quantity
        saving = true
        onAdd(enteredName.trim(), enteredQuantity.trim()) { saved ->
            saving = false
            if (saved && name == enteredName && quantity == enteredQuantity) {
                name = ""
                quantity = ""
            }
        }
        if (fromKeyboard) productFocus.requestFocus()
    }

    val enterModifier = Modifier.onPreviewKeyEvent { event ->
        if (event.key == Key.Enter || event.key == Key.NumPadEnter) {
            if (event.type == KeyEventType.KeyUp) submit(true)
            true
        } else false
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            name, { name = it }, modifier = Modifier.weight(1f).focusRequester(productFocus).then(enterModifier),
            label = { Text(stringResource(R.string.nest_shopping_quick_name)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit(true) }),
            shape = RoundedCornerShape(12.dp)
        )
        OutlinedTextField(
            quantity, { quantity = it }, modifier = Modifier.width(92.dp).then(enterModifier),
            label = { Text(stringResource(R.string.nest_shopping_quick_quantity)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit(true) }),
            shape = RoundedCornerShape(12.dp)
        )
        FilledIconButton(onClick = { submit(false) }, enabled = enabled && !saving && name.isNotBlank(),
            modifier = Modifier.padding(top = 5.dp).size(48.dp)) {
            Icon(Icons.Filled.Add, stringResource(R.string.nest_shopping_add_item))
        }
    }
}

@Composable
private fun ShoppingPane(
    entries: List<ShoppingEntry>, boughtPane: Boolean, nothingPurchased: Boolean, scroll: LazyListState,
    modifier: Modifier = Modifier, boughtCountAction: Int? = null, onOpenBought: () -> Unit = {},
    onClose: (() -> Unit)? = null, onToggle: (ShoppingEntry) -> Unit, onEdit: (ShoppingEntry) -> Unit
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.height(48.dp).fillMaxWidth().padding(start = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (boughtPane) R.string.nest_shopping_show_bought else R.string.nest_shopping_to_buy_count,
                entries.size), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium)
            if (boughtCountAction != null) {
                TextButton(onClick = onOpenBought) {
                    Text(stringResource(R.string.nest_shopping_show_bought, boughtCountAction), maxLines = 1)
                }
            }
            if (onClose != null) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.Close, stringResource(R.string.nest_shopping_close_bought))
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val categories = remember(entries, boughtPane) {
            if (boughtPane) mapOf("" to entries) else entries.groupBy { it.category }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = scroll,
            contentPadding = PaddingValues(top = 6.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (entries.isEmpty()) {
                item("empty") {
                    Text(stringResource(when {
                        boughtPane -> R.string.nest_shopping_none_bought
                        nothingPurchased -> R.string.nest_shopping_first_item
                        else -> R.string.nest_shopping_all_bought
                    }), Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            categories.forEach { (category, group) ->
                if (category.isNotBlank()) item("category-$category") {
                    Text(category, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                items(group, key = { "item-${it.id}" }) { entry ->
                    ShoppingEntryRow(entry, { onToggle(entry) }, { onEdit(entry) })
                }
            }
            if (boughtPane && entries.isNotEmpty()) item("reuse-hint") {
                Text(stringResource(R.string.nest_shopping_keep_buying), Modifier.padding(8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ShoppingEntryRow(entry: ShoppingEntry, onToggle: () -> Unit, onEdit: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surfaceContainer),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).toggleable(value = entry.bought, role = Role.Checkbox,
            onValueChange = { onToggle() }).padding(start = 10.dp, top = 13.dp, bottom = 13.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Icon(if (entry.bought) Icons.Filled.Check else Icons.Filled.RadioButtonUnchecked, contentDescription = null,
                tint = if (entry.bought) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(entry.name, style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (entry.bought) TextDecoration.LineThrough else TextDecoration.None)
                val details = listOf(entry.quantity, if (entry.bought) entry.category else "")
                    .filter { it.isNotBlank() }.joinToString(" · ")
                if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IconButton(onClick = onEdit) {
            Icon(Icons.Filled.Edit, stringResource(R.string.nest_shopping_edit_item), Modifier.size(17.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
private fun ShoppingItemDialog(entry: ShoppingEntry, onDismiss: () -> Unit, onDelete: () -> Unit,
                               onSave: (String, String, String) -> Unit) {
    var name by rememberSaveable(entry.id) { mutableStateOf(entry.name) }
    var quantity by rememberSaveable(entry.id) { mutableStateOf(entry.quantity) }
    var category by rememberSaveable(entry.id) { mutableStateOf(entry.category) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    if (confirmDelete) {
        ShoppingConfirmDialog(R.string.nest_shopping_delete_item,
            stringResource(R.string.nest_shopping_delete_item_confirm, name), { confirmDelete = false }, onDelete)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.nest_shopping_edit_item)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.nest_shopping_item_name)) })
                OutlinedTextField(quantity, { quantity = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.nest_shopping_quantity)) })
                OutlinedTextField(category, { category = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.nest_shopping_category)) })
                TextButton(onClick = { confirmDelete = true }) {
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
