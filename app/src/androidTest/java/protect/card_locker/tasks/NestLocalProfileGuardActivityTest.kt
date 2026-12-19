package protect.card_locker.tasks

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import protect.card_locker.NestHomeActivity

@RunWith(AndroidJUnit4::class)
class NestLocalProfileGuardActivityTest {
    @get:Rule val rule = createAndroidComposeRule<NestHomeActivity>()

    @Test
    fun aStoredVaultSessionHidesSwitchingAndUsesThePrimaryActorForNewTasks() {
        val context = rule.activity.applicationContext
        val vault = context.getSharedPreferences("nest_family_vault_v1", Context.MODE_PRIVATE)
        assumeFalse(vault.contains("session:v1"))
        val db = NestTasksDb.get(context)
        val original = db.currentMember()
        val primary = db.primaryMember()
        val suffix = UUID.randomUUID().toString().take(8)
        val alternateTitle = "QA alternate task $suffix"
        val primaryTitle = "QA principal task $suffix"
        val alternate = db.addMember("QA alternate actor $suffix")
        try {
            db.selectMember(alternate)
            db.save(null, TaskDetails(alternateTitle))
            rule.onNodeWithTag("nest_nav_TASKS").performClick()
            rule.onNodeWithTag("nest_tasks_list").performScrollToNode(hasText(alternateTitle))
            rule.onNodeWithText(alternateTitle).assertIsDisplayed()
            rule.onNodeWithTag("nest_task_family").performClick()
            rule.onNodeWithTag("nest_task_make_primary").assertIsDisplayed()

            assertTrue(vault.edit().putString("session:v1", "synthetic-session-presence-only").commit())
            rule.waitUntil(7_000) {
                rule.onAllNodesWithTag("nest_task_make_primary").fetchSemanticsNodes().isEmpty() &&
                    rule.onAllNodes(hasTestTag("nest_task_family") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("nest_task_family").performClick()
            rule.onNodeWithTag("nest_task_profile_locked").assertIsDisplayed()
            rule.onNodeWithTag("nest_task_make_primary").assertDoesNotExist()
            rule.onNodeWithText(alternateTitle).assertDoesNotExist()
            pressBack()
            rule.onNodeWithTag("nest_task_quick_title").performTextInput(primaryTitle)
            rule.onNodeWithTag("nest_task_quick_add").performClick()
            rule.waitUntil(7_000) { db.tasks().any { it.details.title == primaryTitle } }
            assertEquals(primary, requireNotNull(db.tasks().single { it.details.title == primaryTitle }.owner))
        } finally {
            vault.edit().remove("session:v1").commit()
            db.tasks().filter { it.details.title == primaryTitle || it.details.title == alternateTitle }.forEach { task ->
                task.owner?.let(db::selectMember)
                db.delete(task.id)
            }
            db.selectMember(original)
            db.writableDatabase.delete("task_family", "id=?", arrayOf(alternate.toString()))
        }
    }
}
