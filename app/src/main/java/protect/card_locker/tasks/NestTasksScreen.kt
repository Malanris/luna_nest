package protect.card_locker.tasks

import android.app.DatePickerDialog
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
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.key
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

@Composable
internal fun NestTasksScreen(
    state: NestTasksState, model: NestTasksModel, today: LocalDate, modifier: Modifier = Modifier
) {
    var showDone by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableLongStateOf(0L) }
    val sections = remember(state.tasks, today) { activeTaskSections(state.tasks, today) }
    val completed = remember(state.tasks) {
        state.tasks.filter { it.done }.sortedWith(compareByDescending<NestTask> { it.doneAt }.thenByDescending { it.id })
    }

    fun edit(task: NestTask?) {
        editingId = task?.id ?: 0L
        editing = true
    }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxSize().padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.nest_tasks), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { edit(null) }, enabled = !state.loading, modifier = Modifier.testTag("nest_task_add")) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.nest_task_add), Modifier.padding(start = 4.dp))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !showDone, onClick = { showDone = false }, modifier = Modifier.weight(1f, fill = false).testTag("nest_tasks_active"),
                    label = { Text(stringResource(R.string.nest_tasks_active_count, state.activeCount)) })
                FilterChip(selected = showDone, onClick = { showDone = true }, modifier = Modifier.weight(1f, fill = false).testTag("nest_tasks_done"),
                    label = { Text(stringResource(R.string.nest_tasks_done_count, completed.size)) })
            }
            if (state.error) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.nest_task_error), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = model::refresh) { Text(stringResource(R.string.nest_shopping_retry)) }
                }
            }
            HorizontalDivider(Modifier.padding(top = 4.dp, bottom = 4.dp))
            if (state.loading) {
                CircularProgressIndicator(Modifier.padding(12.dp).size(28.dp))
            } else {
                val empty = if (showDone) completed.isEmpty() else sections.isEmpty()
                key(showDone) {
                    LazyColumn(
                        Modifier.fillMaxSize().testTag("nest_tasks_list"),
                        contentPadding = PaddingValues(top = 6.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (empty) item("empty") {
                            Text(stringResource(if (showDone) R.string.nest_task_empty_done else R.string.nest_task_empty_active),
                                Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (showDone) {
                            items(completed, key = { it.id }) { task ->
                                TaskRow(task, today, { model.setDone(task.id, false) }, { edit(task) })
                            }
                        } else {
                            sections.forEach { (section, tasks) ->
                                item("section-${section.name}") {
                                    Text(stringResource(taskSectionLabel(section)),
                                        Modifier.padding(start = 6.dp, top = 8.dp, bottom = 3.dp),
                                        color = if (section == TaskSection.OVERDUE) MaterialTheme.colorScheme.error
                                            else MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.labelLarge)
                                }
                                items(tasks, key = { it.id }) { task ->
                                    TaskRow(task, today, { model.setDone(task.id, true) }, { edit(task) })
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val existing = state.tasks.firstOrNull { it.id == editingId }
    if (editing && (editingId == 0L || existing != null)) {
        TaskEditor(existing, today, onDismiss = { editing = false },
            onSave = { details, result ->
                model.save(existing?.id, details) { success ->
                    if (success) {
                        if (existing == null) showDone = false
                        editing = false
                    }
                    result(success)
                }
            },
            onDelete = { result ->
                if (existing != null) model.delete(existing.id) { success ->
                    if (success) editing = false
                    result(success)
                }
            })
    }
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
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.getDefault()
    return date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
}

@Composable
private fun TaskRow(task: NestTask, today: LocalDate, onToggle: () -> Unit, onEdit: () -> Unit) {
    val details = task.details
    val isLate = !task.done && details.due?.let { it < today } == true
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).heightIn(min = 60.dp).toggleable(value = task.done, role = Role.Checkbox,
                    onValueChange = { onToggle() }).testTag("nest_task_row_${task.id}").padding(12.dp),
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
                        else if (details.priority == TaskPriority.HIGH && !task.done) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (details.note.isNotBlank()) Text(details.note, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            IconButton(onClick = onEdit) {
                Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.nest_task_edit),
                    modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun TaskEditor(
    task: NestTask?, today: LocalDate, onDismiss: () -> Unit,
    onSave: (TaskDetails, (Boolean) -> Unit) -> Unit, onDelete: ((Boolean) -> Unit) -> Unit
) {
    var title by rememberSaveable(task?.id) { mutableStateOf(task?.details?.title.orEmpty()) }
    var note by rememberSaveable(task?.id) { mutableStateOf(task?.details?.note.orEmpty()) }
    var due by rememberSaveable(task?.id) { mutableStateOf(task?.details?.due?.toEpochDay()) }
    var priority by rememberSaveable(task?.id) { mutableStateOf(task?.details?.priority ?: TaskPriority.NORMAL) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var delete by rememberSaveable { mutableStateOf(false) }
    var priorityMenu by remember { mutableStateOf(false) }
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
                onSave(draft) { saved -> busy = false; failed = !saved }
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
