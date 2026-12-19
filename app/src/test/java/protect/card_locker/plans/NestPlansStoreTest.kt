package protect.card_locker.plans

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NestPlansStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun datesTimesAndNotesPersistAcrossReopenAndEditingMovesAnEvent() {
        val file = "plans-reopen-test.db"
        context.deleteDatabase(file)
        val day = LocalDate.of(2028, 2, 29)
        val meeting = PlanDetails(" Meeting ", day, 570, 600, " Office ", "Agenda")
        val birthday = PlanDetails("Birthday", day)
        val next = PlanDetails("Tomorrow", day.plusDays(1), 0)
        val id = NestPlansDb(context, file).use { store ->
            val saved = store.save(null, meeting)
            store.save(null, next)
            store.save(null, birthday)
            saved
        }
        NestPlansDb(context, file).use { store ->
            val saved = store.events()
            assertEquals(listOf("Birthday", "Meeting", "Tomorrow"), saved.map { it.details.title })
            assertNull(saved[0].details.startMinute)
            assertNull(saved[0].details.endMinute)
            assertEquals(meeting.copy(title = "Meeting", place = "Office"), saved[1].details)
            val moved = PlanDetails("Updated", day.plusDays(2), place = "New place")
            assertEquals(id, store.save(id, moved))
            assertEquals(moved, store.events().last().details)
            store.delete(id)
            assertEquals(listOf(birthday, next), store.events().map { it.details })
        }
    }

    @Test
    fun invalidEditDoesNotChangeStoredEvent() {
        val file = "plans-validation-test.db"
        context.deleteDatabase(file)
        val original = PlanDetails("Class", LocalDate.of(2026, 9, 1), 600, 660)
        NestPlansDb(context, file).use { store ->
            val id = store.save(null, original)
            assertThrows(IllegalArgumentException::class.java) {
                store.save(id, original.copy(endMinute = 599))
            }
            assertEquals(listOf(PlanEvent(id, original)), store.events())
        }
    }
}
