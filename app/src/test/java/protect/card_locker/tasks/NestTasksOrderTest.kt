package protect.card_locker.tasks

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class NestTasksOrderTest {
    private val today = LocalDate.of(2028, 2, 29)

    @Test
    fun separatesOverdueTodayFutureAndNoDateWithoutIncludingDone() {
        val noDate = NestTask(1, TaskDetails("No deadline"))
        val tomorrow = NestTask(2, TaskDetails("Tomorrow", today.plusDays(1)))
        val overdue = NestTask(3, TaskDetails("Overdue", today.minusDays(1)))
        val now = NestTask(4, TaskDetails("Today", today))
        val done = NestTask(5, TaskDetails("Completed", today.minusDays(1)), doneAt = 123L)
        val groups = activeTaskSections(listOf(noDate, tomorrow, overdue, now, done), today)
        assertEquals(listOf(TaskSection.OVERDUE, TaskSection.TODAY, TaskSection.UPCOMING, TaskSection.NO_DATE),
            groups.keys.toList())
        assertEquals(listOf(overdue, now, tomorrow, noDate), groups.values.flatten())
        assertEquals(4, NestTasksState(listOf(noDate, tomorrow, overdue, now, done)).activeCount)
    }

    @Test
    fun sortsClosestDateFirstAndHigherPriorityFirstWithinTheSameDate() {
        val lowToday = NestTask(1, TaskDetails("Low today", today, TaskPriority.LOW))
        val highTomorrow = NestTask(2, TaskDetails("High tomorrow", today.plusDays(1), TaskPriority.HIGH))
        val highToday = NestTask(3, TaskDetails("High today", today, TaskPriority.HIGH))
        val normalToday = NestTask(4, TaskDetails("Normal today", today))
        val groups = activeTaskSections(listOf(normalToday, highTomorrow, lowToday, highToday), today)
        assertEquals(listOf(highToday, normalToday, lowToday, highTomorrow), groups.values.flatten())
        assertEquals(TaskSection.OVERDUE, taskSection(today, today.plusDays(1)))
        assertFalse(TaskDetails("   ").valid)
        assertFalse(TaskDetails("Invalid date", firstTaskDate.minusDays(1)).valid)
    }
}
