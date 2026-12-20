package protect.card_locker.plans

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Event
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlinx.coroutines.delay
import protect.card_locker.R

@Composable
internal fun rememberPlansNow(): LocalDateTime {
    val now by produceState(LocalDateTime.now()) {
        while (true) {
            value = LocalDateTime.now()
            delay(15_000)
        }
    }
    return now
}

@Composable
internal fun plansLocale(): Locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0]
    ?: Locale.ROOT

@Composable
internal fun planTimeLabel(details: PlanDetails): String {
    val start = details.startMinute ?: return stringResource(R.string.nest_plans_all_day)
    val context = LocalContext.current
    val locale = plansLocale()
    val is24 = DateFormat.is24HourFormat(context)
    val format = remember(locale, is24) {
        runCatching {
            DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, if (is24) "Hm" else "hm"), locale)
        }.getOrElse { DateTimeFormatter.ofPattern(if (is24) "HH:mm" else "h:mm a", locale) }
    }
    fun display(minutes: Int) = LocalTime.of(minutes / 60, minutes % 60).format(format)
    return details.endMinute?.let { stringResource(R.string.nest_plans_time_range, display(start), display(it)) }
        ?: display(start)
}

@Composable
internal fun planDateLabel(day: LocalDate, style: FormatStyle = FormatStyle.FULL): String =
    day.format(DateTimeFormatter.ofLocalizedDate(style).withLocale(plansLocale()))

@Composable
internal fun NestPlansScreen(
    state: NestPlansState, model: NestPlanActions, today: LocalDate,
    jumpTo: LocalDate?, onJumpHandled: () -> Unit, modifier: Modifier = Modifier,
    canEdit: Boolean = true, remindersAvailable: Boolean = true
) {
    var selectedEpoch by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    LaunchedEffect(jumpTo) {
        if (jumpTo != null) {
            selectedEpoch = jumpTo.toEpochDay()
            onJumpHandled()
        }
    }
    val selectedDay = LocalDate.ofEpochDay(selectedEpoch)
    val month = YearMonth.from(selectedDay)
    var editing by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableLongStateOf(0L) }
    var editingDay by rememberSaveable { mutableLongStateOf(selectedEpoch) }
    val eventsByDate = remember(state.events) { state.events.groupBy { it.details.day } }
    val dayEvents = eventsByDate[selectedDay].orEmpty()

    fun open(event: PlanEvent?) {
        editingId = event?.id ?: 0L
        editingDay = selectedEpoch
        editing = true
    }

    val calendar: @Composable () -> Unit = {
        CalendarCard(
            month, selectedDay, today, eventsByDate,
            onSelect = { selectedEpoch = it.toEpochDay() },
            onMonth = { next ->
                selectedEpoch = next.atDay(selectedDay.dayOfMonth.coerceAtMost(next.lengthOfMonth())).toEpochDay()
            }
        )
    }

    Column(modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.nest_plans_calendar), Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { selectedEpoch = today.toEpochDay() }) {
                Text(stringResource(R.string.nest_plans_today))
            }
            IconButton(onClick = { open(null) }, enabled = canEdit && !state.loading,
                modifier = Modifier.testTag("nest_plan_add")) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.nest_plans_add),
                    tint = if (state.loading) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
            }
        }
        if (state.events.any { !it.reminderFired && it.details.reminder != null && it.details.day >= today }) {
            PlanReminderAccess()
        }
        if (state.error) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.nest_plans_error), Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.error)
                TextButton(onClick = model::refresh) { Text(stringResource(R.string.nest_shopping_retry)) }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val wide = maxWidth >= 600.dp
            if (wide) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                        item("calendar") { calendar() }
                    }
                    LazyColumn(Modifier.weight(1f).testTag("nest_plans_agenda"), contentPadding = PaddingValues(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        agenda(selectedDay, dayEvents, state.loading) { open(it) }
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize().testTag("nest_plans_agenda"), contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item("calendar") { calendar() }
                    agenda(selectedDay, dayEvents, state.loading) { open(it) }
                }
            }
        }
    }

    val existing = state.events.firstOrNull { it.id == editingId }
    if (editing && (editingId == 0L || existing != null)) {
        PlanEditor(
            existing, LocalDate.ofEpochDay(editingDay), onDismiss = { editing = false },
            canEdit = canEdit, remindersAvailable = remindersAvailable,
            onSave = { details, done ->
                model.save(existing?.id, details) { success ->
                    if (success) {
                        selectedEpoch = details.day.toEpochDay()
                        editing = false
                    }
                    done(success)
                }
            },
            onDelete = { done ->
                if (existing != null) model.delete(existing.id) { success ->
                    if (success) editing = false
                    done(success)
                }
            }
        )
    }
}

@Composable
private fun CalendarCard(
    month: YearMonth, chosen: LocalDate, today: LocalDate, byDate: Map<LocalDate, List<PlanEvent>>,
    onSelect: (LocalDate) -> Unit, onMonth: (YearMonth) -> Unit
) {
    val locale = plansLocale()
    val firstDay = remember(locale) { WeekFields.of(locale).firstDayOfWeek }
    val weeks = remember(month, firstDay) { planMonthDays(month, firstDay) }
    val title = remember(month, locale) {
        month.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
            .replaceFirstChar { it.titlecase(locale) }
    }
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 6.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onMonth(month.minusMonths(1)) },
                    enabled = month > YearMonth.from(firstPlanDate)) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.nest_plans_previous))
                }
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { onMonth(month.plusMonths(1)) },
                    enabled = month < YearMonth.from(lastPlanDate)) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.nest_plans_next))
                }
            }
            Row(Modifier.fillMaxWidth()) {
                repeat(7) { index ->
                    val weekday = firstDay.plus(index.toLong())
                    Box(Modifier.weight(1f).heightIn(min = 28.dp), contentAlignment = Alignment.Center) {
                        Text(weekday.getDisplayName(TextStyle.SHORT_STANDALONE, locale),
                            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                }
            }
            weeks.forEach { week ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    week.forEach { day ->
                        val inMonth = day.month == month.month
                        val active = day == chosen
                        val count = byDate[day].orEmpty().size
                        val date = planDateLabel(day)
                        val accessLabel = if (count > 0) stringResource(R.string.nest_plans_marked_day, date, count) else date
                        val background = when {
                            active -> colors.primary
                            day == today -> colors.secondaryContainer
                            else -> colors.surfaceContainer
                        }
                        val ink = when {
                            active -> colors.onPrimary
                            day == today -> colors.onSecondaryContainer
                            inMonth -> colors.onSurface
                            else -> colors.onSurfaceVariant
                        }
                        Surface(
                            onClick = { onSelect(day) }, enabled = day in firstPlanDate..lastPlanDate,
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                                .testTag("nest_plan_day_${day.toEpochDay()}").semantics {
                                    contentDescription = accessLabel
                                    selected = active
                                },
                            shape = RoundedCornerShape(12.dp), color = background, contentColor = ink,
                            border = if (day == today && !active) BorderStroke(1.dp, colors.outlineVariant) else null
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center) {
                                Text(day.dayOfMonth.toString(), style = MaterialTheme.typography.bodyMedium)
                                if (count > 0) Box(Modifier.size(4.dp).background(
                                    if (active) colors.onPrimary else colors.primary, CircleShape))
                                else Spacer(Modifier.size(4.dp))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}

private fun LazyListScope.agenda(
    day: LocalDate, events: List<PlanEvent>, loading: Boolean,
    onEdit: (PlanEvent) -> Unit
) {
    item("agenda-header") {
        Column(Modifier.fillMaxWidth().padding(top = 6.dp, start = 4.dp, end = 4.dp)) {
            Text(planDateLabel(day), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.nest_plans_agenda), Modifier.padding(vertical = 5.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider()
        }
    }
    if (loading) item("agenda-loading") {
        CircularProgressIndicator(Modifier.padding(12.dp).size(28.dp))
    }
    if (!loading && events.isEmpty()) item("agenda-empty") {
        Text(stringResource(R.string.nest_plans_empty), Modifier.padding(12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    items(events, key = { "event-${it.id}" }) { event ->
        val details = event.details
        Surface(
            onClick = { onEdit(event) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainer
        ) {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Filled.Event, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(planTimeLabel(details), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                    Text(details.title, style = MaterialTheme.typography.titleMedium)
                    if (details.place.isNotBlank()) Text(details.place, style = MaterialTheme.typography.bodySmall)
                    if (details.reminder != null) Text(
                        stringResource(R.string.nest_reminder_summary, planReminderLabel(details.reminder, details.startMinute == null)),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary
                    )
                    if (details.note.isNotBlank()) Text(details.note, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private enum class Picker { DATE, START, END }

@Composable
private fun PlanEditor(
    event: PlanEvent?, day: LocalDate, onDismiss: () -> Unit,
    onSave: (PlanDetails, (Boolean) -> Unit) -> Unit, onDelete: ((Boolean) -> Unit) -> Unit,
    canEdit: Boolean = true, remindersAvailable: Boolean = true
) {
    val previous = event?.details
    var title by rememberSaveable(event?.id) { mutableStateOf(previous?.title.orEmpty()) }
    var chosen by rememberSaveable(event?.id) { mutableLongStateOf((previous?.day ?: day).toEpochDay()) }
    var allDay by rememberSaveable(event?.id) { mutableStateOf(previous?.startMinute == null) }
    var start by rememberSaveable(event?.id) { mutableStateOf(previous?.startMinute ?: 9 * 60) }
    var end by rememberSaveable(event?.id) { mutableStateOf(previous?.endMinute) }
    var place by rememberSaveable(event?.id) { mutableStateOf(previous?.place.orEmpty()) }
    var note by rememberSaveable(event?.id) { mutableStateOf(previous?.note.orEmpty()) }
    var reminder by rememberSaveable(event?.id) { mutableStateOf(previous?.reminder) }
    var picker by rememberSaveable { mutableStateOf<Picker?>(null) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val date = LocalDate.ofEpochDay(chosen)
    val draft = PlanDetails(title, date, start.takeUnless { allDay }, end.takeUnless { allDay }, place, note, reminder)

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { if (!saving) confirmDelete = false },
            title = { Text(stringResource(R.string.nest_plans_delete)) },
            text = { Text(stringResource(if (failed) R.string.nest_plans_error else R.string.nest_plans_delete_confirm)) },
            confirmButton = {
                TextButton(enabled = !saving, onClick = {
                    saving = true
                    onDelete { saved -> saving = false; failed = !saved }
                }) { Text(stringResource(R.string.nest_shopping_delete)) }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { confirmDelete = false; failed = false }) {
                    Text(stringResource(R.string.nest_shopping_cancel))
                }
            }
        )
        return
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(if (event == null) R.string.nest_plans_add else R.string.nest_plans_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, modifier = Modifier.fillMaxWidth().testTag("nest_plan_title"),
                    label = { Text(stringResource(R.string.nest_plans_title)) }, singleLine = true)
                OutlinedButton(onClick = { picker = Picker.DATE }, modifier = Modifier.fillMaxWidth()) {
                    Text(planDateLabel(date, FormatStyle.MEDIUM))
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.nest_plans_all_day), Modifier.weight(1f))
                    val label = stringResource(R.string.nest_plans_all_day)
                    Switch(checked = allDay, onCheckedChange = {
                        allDay = it
                        if (reminder?.allowed(it) == false) reminder = PlanReminder.AT_START
                    },
                        modifier = Modifier.semantics { contentDescription = label })
                }
                if (!allDay) {
                    OutlinedButton(onClick = { picker = Picker.START }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.nest_plans_start, planTimeLabel(draft.copy(endMinute = null))))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { picker = Picker.END }, modifier = Modifier.weight(1f)) {
                            val endTime = end
                            Text(if (endTime == null) stringResource(R.string.nest_plans_add_end)
                            else stringResource(R.string.nest_plans_end, planTimeLabel(draft.copy(startMinute = endTime, endMinute = null))))
                        }
                        if (end != null) TextButton(onClick = { end = null }) { Text(stringResource(R.string.nest_plans_remove_end)) }
                    }
                    if (end != null && end!! <= start) Text(stringResource(R.string.nest_plans_time_error),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (remindersAvailable && canEdit) PlanReminderPicker(allDay, reminder) { reminder = it }
                OutlinedTextField(place, { place = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.nest_plans_place)) }, singleLine = true)
                OutlinedTextField(note, { note = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.nest_plans_note)) }, minLines = 2, maxLines = 4)
                if (failed) Text(stringResource(R.string.nest_plans_error), color = MaterialTheme.colorScheme.error)
                if (event != null && canEdit) TextButton(enabled = !saving, onClick = { failed = false; confirmDelete = true }) {
                    Text(stringResource(R.string.nest_plans_delete), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(enabled = canEdit && draft.valid && !saving, modifier = Modifier.testTag("nest_plan_save"), onClick = {
                saving = true
                onSave(draft) { saved -> saving = false; failed = !saved }
            }) { Text(stringResource(R.string.nest_shopping_save)) }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text(stringResource(R.string.nest_shopping_cancel)) }
        }
    )

    picker?.let { type ->
        PlanPickerDialog(type, date, if (type == Picker.END) end ?: (start + 60).coerceAtMost(1439) else start,
            onDate = { chosen = it.toEpochDay() },
            onTime = { if (type == Picker.END) end = it else start = it },
            onDismiss = { picker = null })
    }
}

@Composable
private fun PlanPickerDialog(
    type: Picker, date: LocalDate, minute: Int, onDate: (LocalDate) -> Unit,
    onTime: (Int) -> Unit, onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val dateSelected by rememberUpdatedState(onDate)
    val timeSelected by rememberUpdatedState(onTime)
    val dismiss by rememberUpdatedState(onDismiss)
    DisposableEffect(context, type) {
        val dialog = if (type == Picker.DATE) {
            DatePickerDialog(context, { _, year, month, day ->
                dateSelected(LocalDate.of(year, month + 1, day))
            }, date.year, date.monthValue - 1, date.dayOfMonth).apply {
                val zone = ZoneId.systemDefault()
                datePicker.minDate = firstPlanDate.atStartOfDay(zone).toInstant().toEpochMilli()
                datePicker.maxDate = lastPlanDate.atStartOfDay(zone).toInstant().toEpochMilli()
            }
        } else {
            TimePickerDialog(context, { _, hour, min -> timeSelected(hour * 60 + min) },
                minute / 60, minute % 60, DateFormat.is24HourFormat(context))
        }
        dialog.setOnDismissListener { dismiss() }
        dialog.show()
        onDispose { dialog.setOnDismissListener(null); dialog.dismiss() }
    }
}
