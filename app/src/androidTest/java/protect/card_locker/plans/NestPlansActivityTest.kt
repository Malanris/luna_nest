package protect.card_locker.plans

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
import protect.card_locker.R

@RunWith(AndroidJUnit4::class)
class NestPlansActivityTest {
    @get:Rule val rule = createAndroidComposeRule<NestHomeActivity>()

    @Test
    fun addingAnEventShowsItOnTheCalendarAfterRecreation() {
        val title = "Synthetic event ${UUID.randomUUID()}"
        val context = rule.activity.applicationContext
        val db = NestPlansDb.get(context)
        rule.onNodeWithTag("nest_nav_PLANS").performClick()
        rule.onNodeWithTag("nest_plan_add").performClick()
        rule.onNodeWithTag("nest_plan_title").performTextInput(title)
        rule.onNodeWithTag("nest_plan_save").performClick()
        fun waitForDiary() {
            rule.waitUntil(7_000) { db.events().any { it.details.title == title } }
            rule.onNodeWithTag("nest_plans_agenda").performScrollToNode(hasText(title))
            rule.onNodeWithText(title).assertIsDisplayed()
        }
        waitForDiary()
        rule.activityRule.scenario.recreate()
        rule.onNodeWithText(rule.activity.getString(R.string.nest_plans_calendar)).assertIsDisplayed()
        waitForDiary()
    }
}
