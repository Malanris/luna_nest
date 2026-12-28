package protect.card_locker

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.preference.PreferenceManager
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NestHomeActivityTest {
    @get:Rule
    val rule = createAndroidComposeRule<NestHomeActivity>()

    @Test
    fun homeTilesShareOneHeight() {
        val sizes = listOf("CARDS", "SHOPPING", "PLANS", "TASKS").map { name ->
            rule.onNodeWithTag("nest_home_tile_$name", useUnmergedTree = true).fetchSemanticsNode().size
        }
        assertEquals(1, sizes.map { it.height }.distinct().size)
        assertTrue(sizes.all { it.height > 0 && it.width > 0 })
        assertTrue(sizes.maxOf { it.width } - sizes.minOf { it.width } <= 1)
    }

    @Test
    fun onlyHomeDisplaysBrandAndGeneralSettings() {
        rule.onNodeWithTag("nest_home_header").assertIsDisplayed()
        rule.onNodeWithTag("nest_home_settings").assertIsDisplayed()
        for (section in listOf("CARDS", "SHOPPING", "PLANS", "TASKS")) {
            rule.onNodeWithTag("nest_nav_$section").performClick()
            rule.waitForIdle()
            rule.onNodeWithTag("nest_home_header").assertIsNotDisplayed()
            rule.onNodeWithTag("nest_home_settings").assertIsNotDisplayed()
        }
        rule.onNodeWithTag("nest_nav_HOME").performClick()
        rule.onNodeWithTag("nest_home_header").assertIsDisplayed()
        rule.onNodeWithTag("nest_home_settings").assertIsDisplayed()
    }

    @Test
    fun tasksSectionStaysOpenAfterRecreation() {
        val activity = rule.activity
        rule.onNodeWithText(activity.getString(R.string.nest_overview)).assertIsDisplayed()
        rule.onNodeWithTag("nest_nav_TASKS").performClick()
        rule.onNodeWithTag("nest_task_add").assertIsDisplayed()
        rule.activityRule.scenario.recreate()
        rule.onNodeWithTag("nest_task_add").assertIsDisplayed()
    }

    @Test
    fun cardsStayInTheSameWindowAndPreferenceTogglesMotionImmediately() {
        val home = rule.activity
        val preferences = PreferenceManager.getDefaultSharedPreferences(home)
        val key = home.getString(R.string.nest_key_disable_tab_animation)
        preferences.edit().putBoolean(key, true).apply()
        try {
            rule.onNodeWithTag("nest_nav_CARDS").performClick()
            rule.runOnIdle {
                assertSame(home, rule.activity)
                assertEquals(View.VISIBLE, home.findViewById<View>(R.id.nestCardsPage).visibility)
                assertEquals(0f, home.findViewById<View>(R.id.nestCardsPage).translationX, 0f)
            }
            rule.onNodeWithTag("nest_nav_SHOPPING").performClick()
            rule.onNodeWithText(home.getString(R.string.nest_shopping_quick_name)).assertIsDisplayed()
            rule.runOnIdle {
                assertEquals(View.GONE, home.findViewById<View>(R.id.nestCardsPage).visibility)
            }
            rule.onNodeWithTag("nest_nav_HOME").performClick()
            rule.onNodeWithText(home.getString(R.string.nest_overview)).assertIsDisplayed()
        } finally {
            preferences.edit().remove(key).apply()
        }
    }
}
