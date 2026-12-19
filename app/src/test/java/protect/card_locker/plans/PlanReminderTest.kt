package protect.card_locker.plans

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class PlanReminderTest {
    private val day = LocalDate.of(2028, 2, 29)

    @Test
    fun allDayRemindersUseNineAndTimedRemindersUseStart() {
        val zone = ZoneOffset.ofHours(7)
        assertEquals(Instant.parse("2028-02-29T02:00:00Z"),
            PlanDetails("All day", day, reminder = PlanReminder.AT_START).reminderWindow(zone)?.trigger)
        assertEquals(Instant.parse("2028-02-28T02:00:00Z"),
            PlanDetails("All day", day, reminder = PlanReminder.ONE_DAY).reminderWindow(zone)?.trigger)
        assertEquals(Instant.parse("2028-02-29T02:30:00Z"),
            PlanDetails("Timed", day, startMinute = 600, reminder = PlanReminder.THIRTY_MINUTES).reminderWindow(zone)?.trigger)
        assertFalse(PlanDetails("No start time", day, reminder = PlanReminder.TEN_MINUTES).valid)
        assertNull(PlanDetails("None", day).reminderWindow(zone))
    }

    @Test
    fun dayBeforeUsesSameWallTimeAcrossDstWhileShortOffsetUsesElapsedMinutes() {
        val zone = ZoneId.of("Europe/Paris")
        val dstDay = LocalDate.of(2026, 3, 29)
        val early = PlanDetails("DST appointment", dstDay, startMinute = 195, reminder = PlanReminder.ONE_DAY)
        assertEquals(Instant.parse("2026-03-28T02:15:00Z"), early.reminderWindow(zone)?.trigger)
        assertEquals(Instant.parse("2026-03-29T00:45:00Z"),
            early.copy(reminder = PlanReminder.THIRTY_MINUTES).reminderWindow(zone)?.trigger)
    }

    @Test
    fun queueIgnoresDeliveredExpiredAndDisabledAndPicksTheNextAlarm() {
        val zone = ZoneOffset.UTC
        val now = Instant.parse("2028-02-29T09:50:00Z")
        val timed = PlanDetails("Timed", day, startMinute = 600, reminder = PlanReminder.TEN_MINUTES)
        val soon = PlanEvent(2, timed.copy(startMinute = 620))
        val due = PlanEvent(1, timed)
        val queued = planReminderQueue(listOf(
            soon, PlanEvent(3, timed, reminderFired = true),
            PlanEvent(4, timed.copy(startMinute = 300)), PlanEvent(5, timed.copy(reminder = null)), due
        ), now, zone)
        assertEquals(listOf(due), queued.due)
        assertEquals(Instant.parse("2028-02-29T10:10:00Z"), queued.next)
        assertNull(planReminderQueue(listOf(soon), now.plusSeconds(12_000), zone).next)
    }

    @Test
    fun changesOfDeviceTimeZoneUseTheSameEventLocalTime() {
        val timed = PlanDetails("Timed", day, startMinute = 600, reminder = PlanReminder.AT_START)
        assertEquals(Instant.parse("2028-02-29T03:00:00Z"), timed.reminderWindow(ZoneOffset.ofHours(7))?.trigger)
        assertEquals(Instant.parse("2028-02-29T07:00:00Z"), timed.reminderWindow(ZoneOffset.ofHours(3))?.trigger)
    }
}
