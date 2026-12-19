package protect.card_locker

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NestHomeActivityTest {
    @get:Rule
    val rule = createAndroidComposeRule<NestHomeActivity>()

    @Test
    fun unfinishedSectionStaysExplicitAfterRecreation() {
        val activity = rule.activity
        rule.onNodeWithText(activity.getString(R.string.nest_overview)).assertIsDisplayed()
        rule.onAllNodesWithText(activity.getString(R.string.nest_plans))[0].performClick()
        val unfinished = activity.getString(R.string.nest_not_ready)
        rule.onNodeWithText(unfinished).assertIsDisplayed()
        rule.activityRule.scenario.recreate()
        rule.onNodeWithText(unfinished).assertIsDisplayed()
    }
}
