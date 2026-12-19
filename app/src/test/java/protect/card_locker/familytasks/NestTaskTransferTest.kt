package protect.card_locker.familytasks

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import protect.card_locker.tasks.NestTask
import protect.card_locker.tasks.NestTasksDb
import protect.card_locker.tasks.TaskDetails
import protect.card_locker.tasks.TaskPriority
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NestTaskTransferTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = SharedTaskScope("https://example.test", "owner", "family")
    private val envelope = SharedTaskEnvelope("op", "remote", "owner", "other", "done", false, "opaque", 3)
    private val details = TaskDetails("Забрать ключи", LocalDate.of(2028, 2, 29), TaskPriority.HIGH, "Взять паспорт")

    @Test
    fun onlyActorsOwnTasksTransferAndFieldsRoundTrip() {
        val task = NestTask(1, details, owner = 42, assignee = 43, submittedAt = 123)
        assertNull(task.outgoingCopy(43))
        val shared = requireNotNull(task.outgoingCopy(42))
        assertEquals("high", shared.priority)
        val row = SharedTaskRow(envelope, shared, pending = false)
        assertEquals(details, row.incomingCopy("owner"))
        assertEquals(details, row.incomingCopy("other"))
        assertNull(row.incomingCopy("unrelated"))
        assertNull(row.copy(pending = true).incomingCopy("owner"))
        assertNull(row.copy(envelope = envelope.copy(deleted = true)).incomingCopy("owner"))
        assertNull(task.copy(details = details.copy(title = "a".repeat(161))).outgoingCopy(42))
    }

    @Test
    fun deviceCopyPreservesCompletionIsIdempotentAndDoesNotUseSelectedSecondary() {
        val file = "transfer-device-test.db"
        context.deleteDatabase(file)
        NestTasksDb(context, file).use { db ->
            val owner = db.primaryMember()
            val secondary = db.addMember("Secondary")
            db.selectMember(secondary)
            fun upload() = db.importSharedCopy(scope.server, scope.accountId, scope.familyId,
                envelope.taskId, owner, details, true)
            assertTrue(upload())
            assertFalse(upload())
            val task = db.tasks().single()
            assertEquals(details, task.details)
            assertTrue(task.done)
            assertNull(task.assignee)
            assertEquals(owner, task.owner)
            assertEquals(secondary, db.currentMember())
            assertEquals(setOf(task.id), db.importedFrom(scope.server, scope.accountId, scope.familyId))
            assertTrue(db.importedFrom(scope.server, "other", scope.familyId).isEmpty())
        }
    }

    @Test
    fun uploadReceiptIsDurableScopedAndClearedOnlyWhenRejectedAndDiscarded() {
        val file = "transfer-upload-test.db"
        context.deleteDatabase(file)
        val fresh = envelope.copy(status = "open", version = 1)
        NestSharedTasksStore(context, file).use { store ->
            assertTrue(store.enqueueCopy(scope, 2, fresh))
            assertFalse(store.enqueueCopy(scope, 2, fresh.copy(taskId = "second", opId = "second")))
        }
        NestSharedTasksStore(context, file).use { store ->
            assertEquals(2L, store.localSource(scope, fresh.taskId))
            assertEquals(setOf(2L), store.uploaded(scope))
            assertTrue(store.uploaded(scope.copy(familyId = "second")).isEmpty())
            assertEquals(listOf(QueuedTask(fresh, false)), store.projection(scope).queue)
            store.dropBlocked(scope, fresh.opId)
            assertEquals(setOf(2L), store.uploaded(scope))
            store.block(scope, fresh.opId)
            store.dropBlocked(scope, fresh.opId)
            assertTrue(store.uploaded(scope).isEmpty())
            assertTrue(store.enqueueCopy(scope, 2, fresh))
            store.acknowledge(scope, fresh)
            assertEquals(setOf(2L), store.uploaded(scope))
            assertTrue(store.projection(scope).queue.isEmpty())
        }
    }
}
