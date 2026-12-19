package protect.card_locker.familytasks

import protect.card_locker.tasks.NestTask
import protect.card_locker.tasks.TaskDetails
import protect.card_locker.tasks.TaskPriority

internal data class LocalTaskTransferPreview(
    val scope: SharedTaskScope,
    val primaryId: Long,
    val primaryName: String,
    val tasks: List<NestTask>,
    val localNames: Map<Long, String>
)

internal enum class TransferResult { COPIED, ALREADY_COPIED, FAILED }

internal fun NestTask.outgoingCopy(primary: Long): SharedTaskDetails? {
    if (owner != primary || !details.valid || details.title.length > 160 || details.note.length > 4000) return null
    return SharedTaskDetails(details.title, details.note, details.due, when (details.priority) {
        TaskPriority.LOW -> "low"
        TaskPriority.NORMAL -> "normal"
        TaskPriority.HIGH -> "high"
    })
}

internal fun SharedTaskRow.incomingCopy(actor: String): TaskDetails? {
    if (pending || envelope.deleted || (envelope.ownerId != actor && envelope.assigneeId != actor)) return null
    return TaskDetails(details.title, details.due, when (details.priority) {
        "low" -> TaskPriority.LOW
        "high" -> TaskPriority.HIGH
        else -> TaskPriority.NORMAL
    }, details.note).takeIf { it.valid }
}
