package protect.card_locker.familytasks

import org.junit.Assert.*
import org.junit.Test

class SharedTaskPresentationTest {
    private fun row(owner: String = "alice", recipient: String? = null, status: String = "open",
        pending: Boolean = false, deleted: Boolean = false) = SharedTaskRow(
        SharedTaskEnvelope("synthetic-op", "synthetic-task", owner, recipient, status, deleted, "", 1),
        SharedTaskDetails("Synthetic task", "Synthetic note"), pending)

    @Test fun ownUnassignedTaskIsCompactAndOtherTasksIdentifyBothPeople() {
        assertNull(row().envelope.peopleForList("alice"))
        assertEquals("alice" to "alice", row().envelope.peopleForList("bob"))
        assertEquals("alice" to "bob", row(recipient = "bob").envelope.peopleForList("alice"))
        assertEquals("alice" to "bob", row(recipient = "bob").envelope.peopleForList("bob"))
        assertEquals("alice" to "bob", row(recipient = "bob").envelope.peopleForList("charlie"))
    }

    @Test fun selfTaskMenuCompletionCopyEditAndDeleteNeverShownToOtherMember() {
        assertEquals(listOf(SharedTaskMenuAction.COMPLETE, SharedTaskMenuAction.COPY,
            SharedTaskMenuAction.EDIT, SharedTaskMenuAction.DELETE), row().menuActions("alice"))
        assertTrue(row().menuActions("bob").isEmpty())
    }

    @Test fun assignedTaskMenuMaintainsExecutorAndOwnerReviewPermissions() {
        val assigned = row(recipient = "bob")
        assertEquals(listOf(SharedTaskMenuAction.COPY, SharedTaskMenuAction.EDIT,
            SharedTaskMenuAction.DELETE), assigned.menuActions("alice"))
        assertEquals(listOf(SharedTaskMenuAction.SUBMIT, SharedTaskMenuAction.COPY), assigned.menuActions("bob"))
        assertTrue(assigned.menuActions("charlie").isEmpty())
        val review = row(recipient = "bob", status = "review")
        assertEquals(listOf(SharedTaskMenuAction.ACCEPT, SharedTaskMenuAction.RETURN, SharedTaskMenuAction.COPY,
            SharedTaskMenuAction.DELETE), review.menuActions("alice"))
        assertEquals(listOf(SharedTaskMenuAction.COPY), review.menuActions("bob"))
        val done = row(recipient = "bob", status = "done")
        assertEquals(listOf(SharedTaskMenuAction.REOPEN, SharedTaskMenuAction.COPY, SharedTaskMenuAction.DELETE), done.menuActions("alice"))
        assertEquals(listOf(SharedTaskMenuAction.COPY), done.menuActions("bob"))
    }

    @Test fun pendingDeletedOrUnknownActorDoesNotExposeActions() {
        assertTrue(row(pending = true).menuActions("alice").isEmpty())
        assertTrue(row(deleted = true).menuActions("alice").isEmpty())
        assertTrue(row().menuActions(null).isEmpty())
    }
}
