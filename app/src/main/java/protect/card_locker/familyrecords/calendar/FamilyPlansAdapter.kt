package protect.card_locker.familyrecords.calendar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.json.JSONObject
import protect.card_locker.familyrecords.FamilyRecord
import protect.card_locker.familyrecords.FamilyRecordKind
import protect.card_locker.familyrecords.FamilyRecordWrite
import protect.card_locker.familyrecords.familyUiIds
import protect.card_locker.plans.NestPlanActions
import protect.card_locker.plans.NestPlansScreen
import protect.card_locker.plans.NestPlansState
import protect.card_locker.plans.PlanDetails
import protect.card_locker.plans.PlanEvent
import protect.card_locker.plans.rememberPlansNow

@Composable
internal fun FamilyPlansAdapter(records: List<FamilyRecord>, canWrite: Boolean,
    submit: (List<FamilyRecordWrite>, (Boolean) -> Unit) -> Unit) {
    val remote = remember(records) {
        val events = records.filter { it.kind == FamilyRecordKind.EVENT }
        val ids = familyUiIds(events.map { it.id })
        events.associateBy { ids.getValue(it.id) }
    }
    val events = remember(remote) {
        remote.mapNotNull { (id, record) -> parseSharedEvent(record.payload)?.let { PlanEvent(id, it) } }
            .sortedWith(compareBy({ it.details.day }, { it.details.startMinute ?: -1 }, { it.id }))
    }
    val actions = object : NestPlanActions {
        override fun refresh() = Unit
        override fun save(id: Long?, details: PlanDetails, done: (Boolean) -> Unit) {
            if (!canWrite) return done(false)
            val old = id?.let { remote[it] }
            if (id != null && (old == null || old.pending)) return done(false)
            val payload = runCatching { details.copy(reminder = null).shareEventPayload() }
                .getOrElse { return done(false) }
            val write = if (old == null) FamilyRecordWrite(FamilyRecordKind.EVENT, payload)
                else FamilyRecordWrite(FamilyRecordKind.EVENT, payload, old.id, old.version)
            submit(listOf(write), done)
        }
        override fun delete(id: Long, done: (Boolean) -> Unit) {
            val row = remote[id]
            if (!canWrite || row == null || row.pending) return done(false)
            submit(listOf(FamilyRecordWrite(FamilyRecordKind.EVENT, JSONObject(), row.id, row.version, deleted = true)), done)
        }
    }
    NestPlansScreen(NestPlansState(events, loading = false), actions, rememberPlansNow().toLocalDate(),
        jumpTo = null, onJumpHandled = {}, canEdit = canWrite, remindersAvailable = false)
}
