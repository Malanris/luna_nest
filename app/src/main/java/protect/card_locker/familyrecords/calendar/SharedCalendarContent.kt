package protect.card_locker.familyrecords.calendar

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import protect.card_locker.R
import protect.card_locker.familyrecords.*
import protect.card_locker.plans.*
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.FormatStyle

internal fun PlanDetails.shareEventPayload(): JSONObject {
    require(valid && title.length <= 160 && place.length <= 240 && note.length <= 4000)
    return JSONObject().put("schema", 1).put("title", title.trim()).put("date", day.toString())
        .put("start_minute", startMinute ?: JSONObject.NULL).put("end_minute", endMinute ?: JSONObject.NULL)
        .put("place", place.trim()).put("note", note.trim())
}
internal fun parseSharedEvent(p: JSONObject): PlanDetails? = runCatching {
    require(p.optInt("schema") == 1)
    fun minute(k: String) = if (p.isNull(k)) null else p.getInt(k)
    PlanDetails(p.getString("title"), LocalDate.parse(p.getString("date")), minute("start_minute"), minute("end_minute"),
        p.optString("place"), p.optString("note")).takeIf { it.valid && it.title.length <= 160 && it.place.length <= 240 && it.note.length <= 4000 }
}.getOrNull()

@Composable
internal fun SharedCalendarContent(records: List<FamilyRecord>, canWrite: Boolean,
    submit: (List<FamilyRecordWrite>, (Boolean) -> Unit) -> Unit) {
    val context = LocalContext.current
    val today = LocalDate.now().coerceIn(firstPlanDate, lastPlanDate)
    var filter by remember { mutableStateOf<LocalDate?>(null) }
    var edit by remember { mutableStateOf<FamilyRecord?>(null) }
    var draft by remember { mutableStateOf<PlanDetails?>(null) }
    var removing by remember { mutableStateOf<FamilyRecord?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val rows = records.filter { it.kind == FamilyRecordKind.EVENT }.mapNotNull { r ->
        parseSharedEvent(r.payload)?.let { r to it }
    }.filter { (_, p) -> filter == null || p.day == filter }
        .sortedWith(compareBy<Pair<FamilyRecord, PlanDetails>> { it.second.day }.thenBy { it.second.startMinute ?: -1 }.thenBy { it.second.title })
    fun write(r: FamilyRecordWrite, finish: () -> Unit) {
        if (busy || !canWrite) return
        busy = true; failed = false
        submit(listOf(r)) { ok -> busy = false; failed = !ok; if (ok) finish() }
    }
    fun datePicker(day: LocalDate, callback: (LocalDate) -> Unit) {
        DatePickerDialog(context, { _, y, m, d -> callback(LocalDate.of(y, m + 1, d)) },
            day.year, day.monthValue - 1, day.dayOfMonth).apply {
            val zone = ZoneId.systemDefault()
            datePicker.minDate = firstPlanDate.atStartOfDay(zone).toInstant().toEpochMilli()
            datePicker.maxDate = lastPlanDate.atStartOfDay(zone).toInstant().toEpochMilli()
        }.show()
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            OutlinedButton(onClick = { datePicker(filter ?: today) { filter = it } }) {
                Text(filter?.let { planDateLabel(it, FormatStyle.MEDIUM) } ?: stringResource(R.string.nest_shared_event_choose_date))
            }
            TextButton(onClick = { filter = if (filter == null) today else null }) {
                Text(stringResource(if (filter == null) R.string.nest_plans_today else R.string.nest_shared_event_all))
            }
        }
        if (canWrite) Row {
            Button(onClick = { edit = null; draft = PlanDetails("", filter ?: today) }) { Text(stringResource(R.string.nest_plans_add)) }
        }
        if (failed) Text(stringResource(R.string.nest_plans_error), color = MaterialTheme.colorScheme.error)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (rows.isEmpty()) item { Text(stringResource(R.string.nest_shared_event_empty)) }
            items(rows, key = { (r, _) -> r.id }) { (r, p) ->
                Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                    EventSummary(p)
                    if (r.pending) Text(stringResource(R.string.nest_shared_event_pending))
                    if (canWrite && !r.pending) Row {
                        TextButton(onClick = { edit = r; draft = p }) { Text(stringResource(R.string.nest_plans_edit)) }
                        TextButton(onClick = { removing = r }) { Text(stringResource(R.string.nest_plans_delete)) }
                    }
                } }
            }
        }
    }
    draft?.takeIf { canWrite }?.let { p ->
        fun timePicker(minute: Int, callback: (Int) -> Unit) {
            TimePickerDialog(context, { _, h, m -> callback(h * 60 + m) }, minute / 60, minute % 60,
                DateFormat.is24HourFormat(context)).show()
        }
        AlertDialog(onDismissRequest = { if (!busy) draft = null },
            title = { Text(stringResource(if (edit == null) R.string.nest_plans_add else R.string.nest_plans_edit)) },
            text = { Column(Modifier.heightIn(max = 425.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(p.title, { draft = p.copy(title = it.take(160)) }, label = { Text(stringResource(R.string.nest_plans_title)) })
                OutlinedButton(onClick = { datePicker(p.day) { draft = p.copy(day = it) } }) { Text(planDateLabel(p.day, FormatStyle.MEDIUM)) }
                Row { Switch(p.startMinute == null, { draft = p.copy(startMinute = if (it) null else 9 * 60, endMinute = null) })
                    Text(stringResource(R.string.nest_plans_all_day), Modifier.padding(12.dp)) }
                p.startMinute?.let { start ->
                    OutlinedButton(onClick = { timePicker(start) { draft = p.copy(startMinute = it) } }) {
                        Text(stringResource(R.string.nest_plans_start, planTimeLabel(PlanDetails("x", p.day, start))))
                    }
                    val end = p.endMinute
                    Row {
                        OutlinedButton(onClick = { timePicker(end ?: (start + 60).coerceAtMost(1439)) { draft = p.copy(endMinute = it) } }) {
                            Text(if (end == null) stringResource(R.string.nest_plans_add_end)
                                else stringResource(R.string.nest_plans_end, planTimeLabel(PlanDetails("x", p.day, end))))
                        }
                        if (end != null) TextButton(onClick = { draft = p.copy(endMinute = null) }) { Text(stringResource(R.string.nest_plans_remove_end)) }
                    }
                    if (end != null && end <= start) Text(stringResource(R.string.nest_plans_time_error), color = MaterialTheme.colorScheme.error)
                }
                OutlinedTextField(p.place, { draft = p.copy(place = it.take(240)) }, label = { Text(stringResource(R.string.nest_plans_place)) })
                OutlinedTextField(p.note, { draft = p.copy(note = it.take(4000)) }, label = { Text(stringResource(R.string.nest_plans_note)) })
            } }, confirmButton = { Button(enabled = p.valid && !busy, onClick = {
                val json = p.shareEventPayload()
                val w = edit?.let { FamilyRecordWrite(FamilyRecordKind.EVENT, json, it.id, it.version) } ?: FamilyRecordWrite(FamilyRecordKind.EVENT, json)
                write(w) { draft = null }
            }) { Text(stringResource(R.string.nest_shopping_save)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { draft = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
    removing?.takeIf { canWrite }?.let { r ->
        AlertDialog(onDismissRequest = { if (!busy) removing = null }, title = { Text(stringResource(R.string.nest_plans_delete)) },
            text = { Text(stringResource(R.string.nest_shared_event_delete)) },
            confirmButton = { Button(enabled = !busy, onClick = {
                write(FamilyRecordWrite(FamilyRecordKind.EVENT, JSONObject(), r.id, r.version, true)) { removing = null }
            }) { Text(stringResource(R.string.nest_plans_delete)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { removing = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
}
@Composable
private fun EventSummary(p: PlanDetails) {
    Text(p.title, style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.nest_plans_summary, planDateLabel(p.day, FormatStyle.MEDIUM), planTimeLabel(p)))
    if (p.place.isNotBlank()) Text(p.place)
    if (p.note.isNotBlank()) Text(p.note)
}
