package protect.card_locker.plans

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Test

class NestPlansDateTest {
    @Test
    fun leapDayAndLocalWeekStart() {
        val month = YearMonth.of(2028, 2)
        val mon = planMonthDays(month, DayOfWeek.MONDAY)
        val sun = planMonthDays(month, DayOfWeek.SUNDAY)
        assertEquals(LocalDate.of(2028, 1, 31), mon.first().first())
        assertEquals(LocalDate.of(2028, 1, 30), sun.first().first())
        assertTrue(mon.flatten().contains(LocalDate.of(2028, 2, 29)))
        assertTrue(mon.all { it.size == 7 })
        assertEquals(29, mon.flatten().count { YearMonth.from(it) == month })
    }

    @Test
    fun layoutsIncludeFourAndSixWeekMonths() {
        assertEquals(4, planMonthDays(YearMonth.of(2027, 2), DayOfWeek.MONDAY).size)
        val august = YearMonth.of(2026, 8)
        val days = planMonthDays(august, DayOfWeek.MONDAY)
        assertEquals(6, days.size)
        assertEquals(31, days.flatten().count { YearMonth.from(it) == august })
    }

    @Test
    fun nextEventKeepsCurrentEventUntilItsEndAndAllDayUntilMidnight() {
        val day = LocalDate.of(2026, 12, 19)
        val now = day.atTime(10, 30)
        assertTrue(PlanDetails("Ongoing", day, 600, 660).isUpcoming(now))
        assertTrue(PlanDetails("All day", day).isUpcoming(now))
        assertTrue(PlanDetails("Tomorrow", day.plusDays(1), 0).isUpcoming(now))
        assertFalse(PlanDetails("Past", day, 600, 629).isUpcoming(now))
        assertFalse(PlanDetails("Just ended", day, 600, 630).isUpcoming(now))
        assertTrue(PlanDetails("Starts now", day, 630).isUpcoming(now))
        assertFalse(PlanDetails("All day", day).isUpcoming(now.plusDays(1)))
        assertFalse(PlanDetails("Yesterday", day.minusDays(1)).isUpcoming(day.atStartOfDay()))
    }

    @Test
    fun rejectsInvalidOrBlankEvents() {
        val day = LocalDate.of(2026, 12, 19)
        assertFalse(PlanDetails("  ", day).valid)
        assertFalse(PlanDetails("Early", firstPlanDate.minusDays(1)).valid)
        assertFalse(PlanDetails("Negative", day, -1).valid)
        assertFalse(PlanDetails("Too late", day, 1440).valid)
        assertFalse(PlanDetails("No start", day, null, 30).valid)
        assertFalse(PlanDetails("End before start", day, 720, 600).valid)
        assertFalse(PlanDetails("Same start and end", day, 720, 720).valid)
        assertTrue(PlanDetails("OK", day, 0, 1439).valid)
    }
}
