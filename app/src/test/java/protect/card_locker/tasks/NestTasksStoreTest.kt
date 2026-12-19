package protect.card_locker.tasks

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
class NestTasksStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun deadlineAndCompletionPersistAndTaskCanBeRestored() {
        val file = "tasks-completion-test.db"
        context.deleteDatabase(file)
        val due = LocalDate.of(2028, 2, 29)
        val task = TaskDetails(" Get keys ", due, TaskPriority.HIGH, "Bring ID")
        val id = NestTasksDb(context, file).use { store ->
            val saved = store.save(null, task)
            store.setDone(saved, true, now = 123L)
            store.setDone(saved, true, now = 456L)
            saved
        }
        NestTasksDb(context, file).use { store ->
            val saved = store.tasks().single()
            assertEquals(task.copy(title = "Get keys"), saved.details)
            assertEquals(123L, requireNotNull(saved.doneAt))
            val edited = TaskDetails("Changed", priority = TaskPriority.LOW)
            assertEquals(id, store.save(id, edited))
            assertTrue(store.tasks().single().done)
            store.setDone(id, false)
            assertEquals(NestTask(id, edited, owner = store.currentMember()), store.tasks().single())
        }
    }

    @Test
    fun rejectingAnInvalidEditAndDeletingOneTaskDoNotChangeItsNeighbor() {
        val file = "tasks-delete-test.db"
        context.deleteDatabase(file)
        NestTasksDb(context, file).use { store ->
            val first = store.save(null, TaskDetails("First"))
            val second = store.save(null, TaskDetails("Second"))
            assertThrows(IllegalArgumentException::class.java) {
                store.save(second, TaskDetails("   "))
            }
            store.delete(first)
            assertEquals(NestTask(second, TaskDetails("Second"), owner = store.currentMember()), store.tasks().single())
        }
    }
}
