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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import protect.card_locker.NestHomeActivity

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
}
