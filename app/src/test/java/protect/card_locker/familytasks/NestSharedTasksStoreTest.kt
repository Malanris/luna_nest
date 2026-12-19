package protect.card_locker.familytasks

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import protect.card_locker.family.NestFamilyCipher
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NestSharedTasksStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = SharedTaskScope("https://nest.example", "account-a", "family-a")

    @Test
    fun queuedCipherSurvivesProcessRestartAndIsIsolatedFromOtherAccountsAndServers() {
        val filename = "nest-family-persistence-test.db"
        context.deleteDatabase(filename)
        val e = envelope()
        NestSharedTasksStore(context, filename).use { it.enqueue(scope, e) }
        NestSharedTasksStore(context, filename).use {
            assertEquals(listOf(QueuedTask(e, false)), it.projection(scope).queue)
            assertTrue(it.projection(scope.copy(accountId = "account-b")).queue.isEmpty())
            assertTrue(it.projection(scope.copy(server = "https://other.example")).queue.isEmpty())
            assertTrue(it.projection(scope.copy(familyId = "family-b")).queue.isEmpty())
            it.acknowledge(scope, e)
            assertEquals(listOf(e), it.projection(scope).tasks)
            assertTrue(it.projection(scope).queue.isEmpty())
            assertEquals(0L, it.cursor(scope))
        }
    }

    @Test
    fun oldPullDoesNotUndoAcknowledgedCompletionAndConflictIsKeptUntilDiscard() {
        val filename = "nest-family-conflict-test.db"
        context.deleteDatabase(filename)
        val e = envelope()
        NestSharedTasksStore(context, filename).use {
            val submitted = e.copy(opId = "op-2", status = "review", version = 2)
            val accepted = submitted.copy(opId = "op-3", status = "done", version = 3)
            it.applyPage(scope, listOf(e), 1)
            it.acknowledge(scope, accepted)
            it.applyPage(scope, listOf(submitted), 2)
            assertEquals(listOf(accepted), it.projection(scope).tasks)
            assertEquals(2L, it.cursor(scope))
            val local = e.copy(opId = "offline-copy", version = 2, status = "review")
            it.enqueue(scope, local)
            it.block(scope, local.opId)
            assertEquals(listOf(QueuedTask(local, true)), it.projection(scope).queue)
            it.dropBlocked(scope, local.opId)
            assertTrue(it.projection(scope).queue.isEmpty())
            assertEquals(listOf(accepted), it.projection(scope).tasks)
        }
    }

    @Test
    fun statusRulesPreserveApprovalAndMetadataAuthenticatesStatusAndScope() {
        val e = envelope()
        assertNull(e.result("owner", SharedTaskAction.COMPLETE))
        assertEquals("review" to false, e.result("executor", SharedTaskAction.SUBMIT))
        val review = e.copy(status = "review")
        assertNull(review.result("executor", SharedTaskAction.ACCEPT))
        assertEquals("done" to false, review.result("owner", SharedTaskAction.ACCEPT))
        assertEquals("open" to false, review.result("owner", SharedTaskAction.RETURN))
        val k = NestFamilyCipher.generateKey()
        val payload = SharedTaskDetails("Private title", "Private note", LocalDate.of(2028, 2, 29))
        val encrypted = NestFamilyCipher.encrypt(k, payload.encode(), review.aad(scope.familyId))
        assertFalse(encrypted.contains("Private title"))
        assertEquals(payload, SharedTaskDetails.decode(NestFamilyCipher.decrypt(k, encrypted, review.aad(scope.familyId))))
        assertTrue(runCatching { NestFamilyCipher.decrypt(k, encrypted,
            review.copy(deleted = true).aad(scope.familyId)) }.isFailure)
        assertTrue(runCatching { NestFamilyCipher.decrypt(k, encrypted, review.aad("other-family")) }.isFailure)
    }

    private fun envelope() =
        SharedTaskEnvelope("op-1", "task-1", "owner", "executor", "open", false, "opaque_encrypted_blob", 1)
}
