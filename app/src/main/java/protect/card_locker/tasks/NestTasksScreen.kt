package protect.card_locker.tasks

import androidx.activity.compose.BackHandler
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledIconButton
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.LayoutDirection
import protect.card_locker.shopping.ShoppingLayout
import protect.card_locker.shopping.rememberShoppingLayoutPreferences
import protect.card_locker.shopping.shoppingLayout
import android.app.DatePickerDialog
import android.graphics.Rect
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import protect.card_locker.R
import protect.card_locker.family.NestLocalProfileGuard

@Composable
internal fun NestTasksScreen(
    state: NestTasksState, model: NestTasksModel, today: LocalDate, active: Boolean, hinge: Rect?, modifier: Modifier = Modifier
) {
    var drawer by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableLongStateOf(0L) }
    var familyMenu by remember { mutableStateOf(false) }
    var addingMember by rememberSaveable { mutableStateOf(false) }
    var choosePrimary by remember { mutableStateOf<Long?>(null) }
    var savingPrimary by remember { mutableStateOf(false) }
    var primaryFailed by remember { mutableStateOf(false) }
    var restricted by remember { mutableStateOf<Boolean?>(null) }
    var profileChecking by remember { mutableStateOf(true) }
    var profileFailed by remember { mutableStateOf(false) }
    var draft by rememberSaveable(state.actor) { mutableStateOf("") }
    var quickAssignee by rememberSaveable(state.actor) { mutableStateOf<Long?>(null) }
    var saving by remember(state.actor) { mutableStateOf(false) }
    val preferences = rememberShoppingLayoutPreferences()
    val completed = state.visible.filter { it.done }.sortedWith(compareByDescending<NestTask> { it.doneAt }.thenByDescending { it.id })
    val review = state.visible.filter { it.inReview }.sortedByDescending { it.submittedAt }
    val sections = remember(state.tasks, state.actor, today) { activeTaskSections(state.visible, today) }
    val selfName = stringResource(R.string.nest_task_me)
    val members = state.members.associate { it.id to it.name.ifEmpty { selfName } }
    val assignees = state.members.filter { it.id != state.actor }
    val actor = state.actor
    val currentName = actor?.let(members::get) ?: selfName
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val guard = remember(context.applicationContext) { NestLocalProfileGuard(context.applicationContext) }
    val profileReady = !state.loading && !profileChecking && !profileFailed && restricted != null && actor != null &&
        (restricted == false || actor == state.primary)

    fun permitLocalAction(): Boolean = profileReady && restricted == guard.restrictToPrimary()

    fun clearProfileUi() {
        familyMenu = false
        editing = false
        addingMember = false
        choosePrimary = null
        primaryFailed = false
        drawer = false
        draft = ""
        quickAssignee = null
        focus.clearFocus()
        keyboard?.hide()
    }

    val clearLatestProfileUi by rememberUpdatedState(::clearProfileUi)
    var requestProfileRefresh by remember { mutableStateOf<(() -> Unit)?>(null) }
    DisposableEffect(guard, model) {
        var generation = 0
        var live = true
        fun verify() {
            if (!live) return
            val next = guard.restrictToPrimary()
            if (restricted != next && (restricted != null || next)) clearLatestProfileUi()
            restricted = next
            profileChecking = true
            profileFailed = false
            val expected = ++generation
            model.refreshAfterProfileChange { ok ->
                if (live && expected == generation) {
                    profileChecking = false
                    profileFailed = !ok
                }
            }
        }
        requestProfileRefresh = ::verify
        val subscription = guard.observe {
            // Access-token refreshes replace the session value, but do not change this policy.
            if (guard.restrictToPrimary() != restricted) verify()
        }
        verify()
        onDispose {
            live = false
            requestProfileRefresh = null
            subscription.close()
        }
    }

    fun edit(task: NestTask?) {
        if (!permitLocalAction()) return
        editingId = task?.id ?: 0L
        editing = true
    }
    fun add() {
        val title = draft.trim()
        if (title.isEmpty() || saving || !permitLocalAction()) return
        val entered = draft
        saving = true
        model.save(null, TaskDetails(title), quickAssignee, expectedActor = actor) {
            saving = false
            if (it && draft == entered) {
                draft = ""
                quickAssignee = null
            }
        }
    }

    Column(modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.nest_tasks), Modifier.weight(1f).padding(start = 4.dp),
                style = MaterialTheme.typography.titleLarge)
            Box {
                TextButton(onClick = { if (permitLocalAction()) familyMenu = true }, enabled = profileReady && !saving,
                    modifier = Modifier.testTag("nest_task_family")) {
                    Text(stringResource(R.string.nest_task_active_profile, if (profileReady) currentName else selfName),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 170.dp))
                }
                DropdownMenu(expanded = familyMenu && profileReady, onDismissRequest = { familyMenu = false }) {
                    if (restricted == true) {
                        Text(stringResource(R.string.nest_task_profile_locked),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.widthIn(max = 260.dp).padding(horizontal = 12.dp, vertical = 6.dp)
                                .testTag("nest_task_profile_locked"))
                    } else {
                        Text(stringResource(R.string.nest_task_switch_profile),
                            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        state.members.forEach { member ->
                            val name = members.getValue(member.id)
                            DropdownMenuItem(text = {
                                Text(if (member.id == state.primary)
                                    stringResource(R.string.nest_task_primary_profile, name) else name)
                            }, enabled = member.id != actor, onClick = {
                                if (permitLocalAction() && restricted == false) {
                                    clearProfileUi()
                                    model.selectMember(member.id)
                                    requestProfileRefresh?.invoke()
                                }
                            })
                        }
                        if (actor != null && actor != state.primary) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.nest_task_make_primary)) },
                                modifier = Modifier.testTag("nest_task_make_primary"), onClick = {
                                    if (permitLocalAction() && restricted == false) {
                                        familyMenu = false
                                        primaryFailed = false
                                        choosePrimary = actor
                                    }
                                })
                        }
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.nest_task_add_profile)) }, onClick = {
                        if (permitLocalAction()) {
                            familyMenu = false
                            addingMember = true
                        }
                    })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(stringResource(R.string.nest_shared_tasks_title)) }, onClick = {
                        familyMenu = false
                        context.startActivity(protect.card_locker.familytasks.NestSharedTasksActivity.intent(context, tasks = true))
                    })
                }
            }
            IconButton(onClick = { edit(null) }, enabled = profileReady, modifier = Modifier.testTag("nest_task_add")) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.nest_task_add))
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(
                draft, { draft = it }, singleLine = true, enabled = profileReady,
                modifier = Modifier.weight(1f).testTag("nest_task_quick_title").onPreviewKeyEvent {
                    if (it.key == Key.Enter || it.key == Key.NumPadEnter) {
                        if (it.type == KeyEventType.KeyUp) add()
                        true
                    } else false
                },
                label = { Text(stringResource(R.string.nest_task_title)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }),
                shape = RoundedCornerShape(12.dp)
            )
            FilledIconButton(onClick = { add() }, enabled = draft.isNotBlank() && !saving && profileReady,
                modifier = Modifier.testTag("nest_task_quick_add")) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.nest_task_add))
            }
        }
        if (profileReady && assignees.isNotEmpty()) {
            TaskAssigneePicker(assignees, members, quickAssignee, { quickAssignee = it }, enabled = !saving,
                modifier = Modifier.testTag("nest_task_quick_assignee"))
        }
        if (state.error || profileFailed) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.nest_task_error), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { requestProfileRefresh?.invoke() }) { Text(stringResource(R.string.nest_shopping_retry)) }
            }
        }
        if (!profileReady) {
            if (!profileFailed) CircularProgressIndicator(Modifier.padding(12.dp).size(28.dp))
        } else {
            var originX by remember { mutableFloatStateOf(0f) }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp)
                .onGloballyPositioned { if (hinge != null) originX = it.positionInWindow().x }) {
                val width = maxWidth
                val density = LocalDensity.current
                val leftWidth = hinge?.let { with(density) { (it.left - originX).toDp() } }
                val hingeWidth = hinge?.let { with(density) { it.width().toDp() } } ?: 0.dp
                val separates = leftWidth != null && leftWidth >= 220.dp && width - leftWidth - hingeWidth >= 220.dp
                val layout = shoppingLayout(width.value + 24f, preferences.compact, preferences.swap, separates)
                val side = layout == ShoppingLayout.SLIDE_LEFT || layout == ShoppingLayout.SLIDE_RIGHT
                val onLeft = layout == ShoppingLayout.SLIDE_LEFT
                val open = side && drawer && active
                BackHandler(enabled = open) { drawer = false }
                val openDrawer = {
                    focus.clearFocus()
                    keyboard?.hide()
                    drawer = true
                }
                val latestOpen by rememberUpdatedState(openDrawer)
                val drag = Modifier.pointerInput(onLeft, open) {
                    var dx = 0f
                    val threshold = 64.dp.toPx()
                    detectHorizontalDragGestures(
                        onDragStart = { dx = 0f },
                        onHorizontalDrag = { change, amount -> change.consume(); dx += amount },
                        onDragEnd = {
                            val towards = if (onLeft) dx else -dx
                            if (!open && towards > threshold) latestOpen()
                            if (open && towards < -threshold) drawer = false
                        }
                    )
                }
                val renderRow: @Composable (NestTask) -> Unit = { task ->
                    TaskRow(task, today, actor, members,
                        { if (permitLocalAction()) model.act(task.id, it, expectedActor = actor) }, { edit(task) })
                }
                val pending: @Composable (Modifier) -> Unit = { pane ->
                    Column(pane) {
                        TaskPaneTitle(stringResource(R.string.nest_tasks_active_count, state.activeCount)) {
                            if (side) TextButton(onClick = openDrawer, modifier = Modifier.testTag("nest_tasks_done")) {
                                Text(stringResource(R.string.nest_tasks_done_count, completed.size))
                            }
                        }
                        LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("nest_tasks_list"),
                            contentPadding = PaddingValues(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (review.isNotEmpty()) {
                                item("review") { TaskGroupHeader(R.string.nest_task_review, false) }
                                items(review, key = { it.id }) { renderRow(it) }
                            }
                            if (review.isEmpty() && sections.isEmpty()) item("empty") {
                                Text(stringResource(R.string.nest_task_empty_active), Modifier.padding(12.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            sections.forEach { (section, rows) ->
                                item("section-${section.name}") { TaskGroupHeader(taskSectionLabel(section), section == TaskSection.OVERDUE) }
                                items(rows, key = { it.id }) { renderRow(it) }
                            }
                        }
                    }
                }
                val done: @Composable (Modifier, Boolean) -> Unit = { pane, closable ->
                    Column(pane) {
                        TaskPaneTitle(stringResource(R.string.nest_tasks_done_count, completed.size)) {
                            if (closable) IconButton(onClick = { drawer = false }, modifier = Modifier.testTag("nest_tasks_close_done")) {
                                Icon(Icons.Filled.Close, stringResource(R.string.nest_task_close_done))
                            }
                        }
                        LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("nest_tasks_done_list"),
                            contentPadding = PaddingValues(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (completed.isEmpty()) item("empty") {
                                Text(stringResource(R.string.nest_task_empty_done), Modifier.padding(12.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            items(completed, key = { it.id }) { renderRow(it) }
                        }
                    }
                }
                when (layout) {
                    ShoppingLayout.BOUGHT_LEFT, ShoppingLayout.BOUGHT_RIGHT -> {
                        val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                        val doneFirst = (layout == ShoppingLayout.BOUGHT_LEFT) != isRtl
                        Row(Modifier.fillMaxSize()) {
                            val gap = if (separates) maxOf(hingeWidth, 10.dp) else 12.dp
                            val left = leftWidth?.minus((gap - hingeWidth) / 2)
                            val first = if (isRtl && left != null) width - left - gap else left
                            val firstPane = (if (separates && first != null) Modifier.width(first)
                                else Modifier.weight(1f)).fillMaxHeight()
                            val secondPane = Modifier.weight(1f).fillMaxHeight()
                            if (doneFirst) done(firstPane, false) else pending(firstPane)
                            Spacer(Modifier.width(gap))
                            if (doneFirst) pending(secondPane) else done(secondPane, false)
                        }
                    }
                    ShoppingLayout.STACKED -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        pending(Modifier.weight(1f).fillMaxWidth())
                        done(Modifier.weight(1f).fillMaxWidth(), false)
                    }
                    else -> Box(Modifier.fillMaxSize()) {
                        pending(Modifier.fillMaxSize().then(if (open) Modifier.semantics { hideFromAccessibility() } else drag))
                        if (open) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .46f)).clickable { drawer = false })
                        val direction = if (onLeft) -1 else 1
                        androidx.compose.animation.AnimatedVisibility(
                            open, modifier = Modifier.align(if (onLeft) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight),
                            enter = slideInHorizontally { direction * it }, exit = slideOutHorizontally { direction * it }
                        ) {
                            Surface(Modifier.fillMaxHeight().fillMaxWidth(.80f).then(drag).pointerInput(Unit) { detectTapGestures {} },
                                shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shadowElevation = 6.dp) {
                                done(Modifier.fillMaxSize().padding(horizontal = 8.dp), true)
                            }
                        }
                    }
                }
            }
        }
    }

    val existing = state.visible.firstOrNull { it.id == editingId && it.editableBy(state.actor) }
    if (profileReady && editing && (editingId == 0L || existing != null)) {
        TaskEditor(existing, today, assignees, members, onDismiss = { editing = false },
            onSave = { details, assignee, result ->
                if (!permitLocalAction()) result(false)
                else model.save(existing?.id, details, assignee, expectedActor = actor) { success ->
                    if (success) { drawer = false; editing = false }
                    result(success)
                }
            },
            onDelete = { result ->
                if (!permitLocalAction()) result(false)
                else if (existing != null) model.delete(existing.id, expectedActor = actor) { success ->
                    if (success) editing = false
                    result(success)
                }
            })
    }
    if (profileReady && addingMember) {
        var name by rememberSaveable { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!busy) addingMember = false },
            title = { Text(stringResource(R.string.nest_task_add_profile)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.nest_task_profiles_explanation))
                    OutlinedTextField(name, { name = it.take(60) }, singleLine = true,
                        modifier = Modifier.testTag("nest_task_member_name"),
                        label = { Text(stringResource(R.string.nest_task_profile_name)) })
                    if (failed) Text(stringResource(R.string.nest_task_profile_error), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && !busy, modifier = Modifier.testTag("nest_task_member_save"), onClick = {
                    if (!permitLocalAction()) return@TextButton
                    busy = true
                    model.addMember(name) { ok ->
                        busy = false
                        failed = !ok
                        if (ok) addingMember = false
                    }
                }) { Text(stringResource(R.string.nest_shopping_save)) }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { addingMember = false }) {
                Text(stringResource(R.string.nest_shopping_cancel))
            } }
        )
    }
    val requestedPrimary = choosePrimary
    if (profileReady && restricted == false && requestedPrimary != null && requestedPrimary == actor &&
        requestedPrimary != state.primary) {
        AlertDialog(
            onDismissRequest = { if (!savingPrimary) choosePrimary = null },
            title = { Text(stringResource(R.string.nest_task_make_primary)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.nest_task_make_primary_explanation, currentName))
                    if (primaryFailed) Text(stringResource(R.string.nest_task_error), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = !savingPrimary, modifier = Modifier.testTag("nest_task_confirm_primary"), onClick = {
                    if (!permitLocalAction() || restricted != false) return@TextButton
                    savingPrimary = true
                    model.makePrimary { ok ->
                        savingPrimary = false
                        primaryFailed = !ok
                        if (ok) choosePrimary = null
                    }
                }) { Text(stringResource(R.string.nest_task_make_primary_confirm)) }
            },
            dismissButton = {
                TextButton(enabled = !savingPrimary, onClick = { choosePrimary = null; primaryFailed = false }) {
                    Text(stringResource(R.string.nest_shopping_cancel))
                }
            },
        )
    }
}

@Composable
private fun TaskPaneTitle(title: String, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleMedium)
        action()
    }
    HorizontalDivider()
}

@Composable
private fun TaskGroupHeader(@StringRes label: Int, overdue: Boolean) {
    Text(stringResource(label), Modifier.padding(start = 6.dp, top = 8.dp, bottom = 3.dp),
        color = if (overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.labelLarge)
}

@StringRes
private fun taskSectionLabel(section: TaskSection): Int = when (section) {
    TaskSection.OVERDUE -> R.string.nest_task_overdue
    TaskSection.TODAY -> R.string.nest_plans_today
    TaskSection.UPCOMING -> R.string.nest_task_upcoming
    TaskSection.NO_DATE -> R.string.nest_task_no_date
}

@StringRes
private fun taskPriorityLabel(priority: TaskPriority): Int = when (priority) {
    TaskPriority.HIGH -> R.string.nest_task_priority_high
    TaskPriority.NORMAL -> R.string.nest_task_priority_normal
    TaskPriority.LOW -> R.string.nest_task_priority_low
}

@Composable
private fun taskDateLabel(date: LocalDate): String {
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.ROOT
    return date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
}

@Composable
private fun TaskRow(
    task: NestTask, today: LocalDate, actor: Long?, members: Map<Long, String>,
    onAction: (TaskCommand) -> Unit, onEdit: () -> Unit
) {
    val details = task.details
    val isLate = !task.done && !task.inReview && details.due?.let { it < today } == true
    val toggle = listOf(TaskCommand.COMPLETE, TaskCommand.REOPEN).firstOrNull { task.allows(actor, it) }
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(14.dp)) {
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).heightIn(min = 60.dp)
                        .then(if (toggle != null) Modifier.toggleable(value = task.done, role = Role.Checkbox,
                            onValueChange = { onAction(toggle) }) else Modifier)
                        .testTag("nest_task_row_${task.id}").padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(if (task.done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                        contentDescription = null, tint = if (task.done) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(details.title, style = MaterialTheme.typography.titleMedium,
                            textDecoration = if (task.done) TextDecoration.LineThrough else TextDecoration.None)
                        val dueLabel = details.due?.let { taskDateLabel(it) }
                        val priorityLabel = details.priority.takeIf { it != TaskPriority.NORMAL }?.let {
                            stringResource(taskPriorityLabel(it))
                        }
                        val subtitle = listOfNotNull(dueLabel, priorityLabel).joinToString(" · ")
                        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                            color = if (isLate) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                        if (task.assignee != null) Text(
                            stringResource(R.string.nest_task_people, task.owner?.let(members::get).orEmpty(), members[task.assignee].orEmpty()),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (details.note.isNotBlank()) Text(details.note, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (task.editableBy(actor)) IconButton(onClick = onEdit) {
                    Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.nest_task_edit),
                        modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (task.allows(actor, TaskCommand.SUBMIT)) {
                TextButton(onClick = { onAction(TaskCommand.SUBMIT) }, modifier = Modifier.padding(start = 8.dp)) {
                    Text(stringResource(R.string.nest_task_submit))
                }
            }
            if (task.allows(actor, TaskCommand.ACCEPT)) {
                Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { onAction(TaskCommand.ACCEPT) }) { Text(stringResource(R.string.nest_task_accept)) }
                    TextButton(onClick = { onAction(TaskCommand.RETURN) }) { Text(stringResource(R.string.nest_task_return)) }
                }
            }
        }
    }
}

@Composable
private fun TaskAssigneePicker(
    assignees: List<FamilyMember>, names: Map<Long, String>, selected: Long?, onSelected: (Long?) -> Unit,
    enabled: Boolean, modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled, modifier = modifier) {
            Text(stringResource(R.string.nest_task_recipient,
                selected?.let(names::get) ?: stringResource(R.string.nest_task_myself)),
                modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.nest_task_myself)) }, onClick = {
                expanded = false
                onSelected(null)
            })
            assignees.forEach { member ->
                DropdownMenuItem(text = { Text(names.getValue(member.id)) }, onClick = {
                    expanded = false
                    onSelected(member.id)
                })
            }
        }
    }
}

@Composable
private fun TaskEditor(
    task: NestTask?, today: LocalDate, assignees: List<FamilyMember>, names: Map<Long, String>, onDismiss: () -> Unit,
    onSave: (TaskDetails, Long?, (Boolean) -> Unit) -> Unit, onDelete: ((Boolean) -> Unit) -> Unit
) {
    var title by rememberSaveable(task?.id) { mutableStateOf(task?.details?.title.orEmpty()) }
    var note by rememberSaveable(task?.id) { mutableStateOf(task?.details?.note.orEmpty()) }
    var due by rememberSaveable(task?.id) { mutableStateOf(task?.details?.due?.toEpochDay()) }
    var priority by rememberSaveable(task?.id) { mutableStateOf(task?.details?.priority ?: TaskPriority.NORMAL) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var delete by rememberSaveable { mutableStateOf(false) }
    var priorityMenu by remember { mutableStateOf(false) }
    var assignee by rememberSaveable(task?.id) { mutableStateOf(task?.assignee) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val date = due?.let(LocalDate::ofEpochDay)
    val draft = TaskDetails(title, date, priority, note)

    if (delete) {
        AlertDialog(
            onDismissRequest = { if (!busy) { delete = false; failed = false } },
            title = { Text(stringResource(R.string.nest_task_delete)) },
            text = { Text(stringResource(if (failed) R.string.nest_task_error else R.string.nest_task_delete_confirm)) },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    onDelete { saved -> busy = false; failed = !saved }
                }) { Text(stringResource(R.string.nest_shopping_delete)) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { delete = false; failed = false }) {
                    Text(stringResource(R.string.nest_shopping_cancel))
                }
            }
        )
        return
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(if (task == null) R.string.nest_task_add else R.string.nest_task_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, modifier = Modifier.fillMaxWidth().testTag("nest_task_title"),
                    label = { Text(stringResource(R.string.nest_task_title)) }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { picker = true }, modifier = Modifier.weight(1f)) {
                        Text(if (date != null) stringResource(R.string.nest_task_due_label, taskDateLabel(date))
                            else stringResource(R.string.nest_task_choose_due))
                    }
                    if (date != null) TextButton(onClick = { due = null }) {
                        Text(stringResource(R.string.nest_task_clear_due))
                    }
                }
                Box(Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { priorityMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.nest_task_priority_label, stringResource(taskPriorityLabel(priority))),
                            Modifier.weight(1f))
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                    }
                    DropdownMenu(expanded = priorityMenu, onDismissRequest = { priorityMenu = false }) {
                        TaskPriority.entries.reversed().forEach { option ->
                            DropdownMenuItem(text = { Text(stringResource(taskPriorityLabel(option))) }, onClick = {
                                priority = option
                                priorityMenu = false
                            })
                        }
                    }
                }
                if (assignees.isNotEmpty() || assignee != null) {
                    TaskAssigneePicker(assignees, names, assignee, { assignee = it },
                        enabled = !busy && task?.done != true && task?.inReview != true,
                        modifier = Modifier.fillMaxWidth().testTag("nest_task_edit_assignee"))
                }
                OutlinedTextField(note, { note = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.nest_plans_note)) }, minLines = 2, maxLines = 4)
                if (failed) Text(stringResource(R.string.nest_task_error), color = MaterialTheme.colorScheme.error)
                if (task != null) TextButton(enabled = !busy, onClick = { failed = false; delete = true }) {
                    Text(stringResource(R.string.nest_task_delete), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(enabled = draft.valid && !busy, modifier = Modifier.testTag("nest_task_save"), onClick = {
                busy = true
                onSave(draft, assignee) { saved -> busy = false; failed = !saved }
            }) { Text(stringResource(R.string.nest_shopping_save)) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.nest_shopping_cancel)) }
        }
    )
    if (picker) TaskDatePicker(date ?: today, { due = it.toEpochDay() }, { picker = false })
}

@Composable
private fun TaskDatePicker(initial: LocalDate, onSelect: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val selected by rememberUpdatedState(onSelect)
    val dismiss by rememberUpdatedState(onDismiss)
    DisposableEffect(context) {
        val date = initial.coerceIn(firstTaskDate, lastTaskDate)
        val picker = DatePickerDialog(context, { _, year, month, day ->
            selected(LocalDate.of(year, month + 1, day))
        }, date.year, date.monthValue - 1, date.dayOfMonth)
        val zone = ZoneId.systemDefault()
        picker.datePicker.minDate = firstTaskDate.atStartOfDay(zone).toInstant().toEpochMilli()
        picker.datePicker.maxDate = lastTaskDate.atStartOfDay(zone).toInstant().toEpochMilli()
        picker.setOnDismissListener { dismiss() }
        picker.show()
        onDispose { picker.setOnDismissListener(null); picker.dismiss() }
    }
}
