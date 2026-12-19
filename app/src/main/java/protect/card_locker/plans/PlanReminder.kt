package protect.card_locker.plans

import java.time.Instant
import java.time.ZoneId
import protect.card_locker.R

internal enum class PlanReminder(val minutes: Int, val label: Int) {
    AT_START(0, R.string.nest_reminder_at_start),
    TEN_MINUTES(10, R.string.nest_reminder_ten_minutes),
    THIRTY_MINUTES(30, R.string.nest_reminder_thirty_minutes),
    ONE_HOUR(60, R.string.nest_reminder_hour),
    ONE_DAY(1440, R.string.nest_reminder_day);

    fun allowed(allDay: Boolean): Boolean = !allDay || this == AT_START || this == ONE_DAY

    companion object {
        fun fromMinutes(value: Int): PlanReminder? = entries.firstOrNull { it.minutes == value }
    }
}

internal data class ReminderWindow(val trigger: Instant, val expires: Instant)

internal fun PlanDetails.reminderWindow(zone: ZoneId): ReminderWindow? {
    val option = reminder ?: return null
    if (!option.allowed(startMinute == null)) return null
    val occurrence = day.atStartOfDay().plusMinutes((startMinute ?: 9 * 60).toLong())
    // Day-before uses the same local wall time, even across a DST transition.
    // Short offsets use elapsed minutes so the trigger stays before the event across a clock change.
    val start = occurrence.atZone(zone).toInstant()
    val trigger = if (option == PlanReminder.ONE_DAY) occurrence.minusDays(1).atZone(zone).toInstant()
        else start.minusSeconds(option.minutes.toLong() * 60)
    val expires = start.plusSeconds(60 * 60)
    return ReminderWindow(trigger, expires)
}

internal data class ReminderQueue(val due: List<PlanEvent>, val next: Instant?)

internal fun planReminderQueue(events: List<PlanEvent>, now: Instant, zone: ZoneId): ReminderQueue {
    val applicable = events.asSequence().filterNot { it.reminderFired }.mapNotNull { event ->
        val window = event.details.reminderWindow(zone) ?: return@mapNotNull null
        if (now > window.expires) return@mapNotNull null
        window.trigger to event
    }.sortedBy { it.first }.toList()
    return ReminderQueue(applicable.takeWhile { it.first <= now }.map { it.second },
        applicable.firstOrNull { it.first > now }?.first)
}
