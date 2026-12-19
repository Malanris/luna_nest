package protect.card_locker.tasks

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import protect.card_locker.NestHomeActivity
import protect.card_locker.R

@RunWith(AndroidJUnit4::class)
class NestTasksActivityTest {
    @get:Rule val rule = createAndroidComposeRule<NestHomeActivity>()

    @Test
    fun createCompleteAndRestoreLocalTask() {
        val title = "Synthetic task ${UUID.randomUUID()}"
        val db = NestTasksDb.get(rule.activity.applicationContext)
        try {
            rule.onNodeWithTag("nest_nav_TASKS").performClick()
            rule.onNodeWithTag("nest_task_add").performClick()
            rule.onNodeWithTag("nest_task_title").performTextInput(title)
            rule.onNodeWithTag("nest_task_save").performClick()
            rule.waitUntil(7_000) { db.tasks().any { it.details.title == title } }
            rule.onNodeWithTag("nest_tasks_list").performScrollToNode(hasText(title))
            rule.onNodeWithText(title).assertIsDisplayed().performClick()
            rule.waitUntil(7_000) { db.tasks().any { it.details.title == title && it.done } }

            val narrow = rule.onAllNodesWithTag("nest_tasks_done").fetchSemanticsNodes().isNotEmpty()
            if (narrow) rule.onNodeWithTag("nest_tasks_done").performClick()
            rule.onNodeWithTag("nest_tasks_done_list").performScrollToNode(hasText(title))
            rule.onNodeWithText(title).assertIsDisplayed().performClick()
            rule.waitUntil(7_000) { db.tasks().any { it.details.title == title && !it.done } }
            if (narrow) rule.onNodeWithTag("nest_tasks_close_done").performClick()
            rule.onNodeWithTag("nest_tasks_list").performScrollToNode(hasText(title))
            rule.onNodeWithText(title).assertIsDisplayed()
        } finally {
            db.tasks().filter { it.details.title == title }.forEach { db.delete(it.id) }
        }
    }

    @Test
    fun addingMemberThenAssigningFromQuickEntryKeepsCurrentProfile() {
        val memberName = "QA " + UUID.randomUUID().toString().take(8)
        val title = "Synthetic assigned task " + UUID.randomUUID().toString().take(8)
        val db = NestTasksDb.get(rule.activity.applicationContext)
        val primary = db.currentMember()
        try {
            rule.onNodeWithTag("nest_nav_TASKS").performClick()
            rule.onNodeWithTag("nest_task_family").performClick()
            rule.onNodeWithText(rule.activity.getString(R.string.nest_task_add_profile)).performClick()
            rule.onNodeWithTag("nest_task_member_name").performTextInput(memberName)
            rule.onNodeWithTag("nest_task_member_save").performClick()
            rule.waitUntil(7_000) { db.members().any { it.name == memberName } }

            val recipient = db.members().single { it.name == memberName }.id
            assertEquals(primary, db.currentMember())
            rule.onNodeWithTag("nest_task_quick_assignee").performClick()
            rule.onNodeWithText(memberName).performClick()
            rule.onNodeWithTag("nest_task_quick_title").performTextInput(title)
            rule.onNodeWithTag("nest_task_quick_add").performClick()
            rule.waitUntil(7_000) { db.tasks().any { it.details.title == title } }

            val task = db.tasks().single { it.details.title == title }
            assertEquals(primary, db.currentMember())
            assertEquals(primary, task.owner)
            assertEquals(recipient, task.assignee)
        } finally {
            db.tasks().filter { it.details.title == title }.forEach { db.delete(it.id) }
            db.writableDatabase.delete("task_family", "name = ?", arrayOf(memberName))
        }
    }
}
