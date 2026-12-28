package protect.card_locker.familyrecords

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import protect.card_locker.R
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import protect.card_locker.NestTheme
import protect.card_locker.familyrecords.cards.SharedCardsContent
import protect.card_locker.familytasks.SharedTaskScope

@RunWith(AndroidJUnit4::class)
class SharedCardsBottomBarTest {
    @get:Rule val rule = createComposeRule()

    @Test fun searchBarStaysBelowGridAndClearingSearchRestoresCards() {
        val records = listOf(FamilyRecord("synthetic-card", FamilyRecordKind.CARD,
            JSONObject().put("name", "Demo store").put("code", "TEST-001").put("format", "CODE_128"), 1, false))
        rule.setContent {
            NestTheme(LocalContext.current) {
                SharedCardsContent(records, false, SharedTaskScope("https://example.test", "synthetic-account", "synthetic-family"),
                    active = false)
            }
        }
        val grid = rule.onNodeWithTag("nest_family_card_grid")
        val bar = rule.onNodeWithTag("nest_family_card_search_bar")
        assertTrue(grid.fetchSemanticsNode().boundsInRoot.bottom <= bar.fetchSemanticsNode().boundsInRoot.top)
        rule.onNodeWithTag("nest_family_card_search_toggle").performClick()
        rule.onNodeWithTag("nest_family_card_search_input").assertIsDisplayed().performTextInput("not-a-match")
        val noMatches = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.noMatchingGiftCards)
        rule.onNodeWithText(noMatches).assertIsDisplayed()
        rule.onNodeWithTag("nest_family_card_search_toggle").performClick()
        rule.onNodeWithTag("nest_family_card_search_input").assertDoesNotExist()
        rule.onNodeWithText(noMatches).assertDoesNotExist()
    }
}
