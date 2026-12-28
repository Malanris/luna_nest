package protect.card_locker.familytasks

import org.junit.Assert.*
import org.junit.Test

class SharedTaskPresentationTest {
    private fun row(owner: String = "alice", recipient: String? = null, status: String = "open",
        pending: Boolean = false, deleted: Boolean = false) = SharedTaskRow(
        SharedTaskEnvelope("synthetic-op", "synthetic-task", owner, recipient, status, deleted, "", 1),
        SharedTaskDetails("Synthetic task", "Synthetic note"), pending)

    private val names = mapOf("alice" to "Alice", "bob" to "Bob", "charlie" to "Alice")
    private fun SharedTaskRow.label() = envelope.peopleLabel(names, "Family member", "%1\$s (self)", "%1\$s → %2\$s")

    @Test fun selfAssignedTaskShowsActualNameForEveryViewer() {
        assertEquals("Alice (self)", row().label())
        assertEquals("Alice (self)", row(recipient = "alice").label())
        assertEquals("Bob (self)", row(owner = "bob").label())
    }

    @Test fun assignedTasksShowAuthorThenRecipientEvenWithIdenticalNames() {
        assertEquals("Alice → Bob", row(recipient = "bob").label())
        assertEquals("Bob → Alice", row(owner = "bob", recipient = "alice").label())
        assertEquals("Alice → Alice", row(recipient = "charlie").label())
    }

    @Test fun unknownAndBlankNamesNeverExposeAccountIds() {
        val missing = row(owner = "unknown", recipient = "bob").envelope
        assertEquals("Family member → Family member", missing.peopleLabel(mapOf("bob" to " "),
            "Family member", "%1\$s (self)", "%1\$s → %2\$s"))
        assertEquals("Family member (self)", row(owner = "unknown").label())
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
