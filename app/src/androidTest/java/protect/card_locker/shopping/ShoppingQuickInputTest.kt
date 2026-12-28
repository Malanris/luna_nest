package protect.card_locker.shopping

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ShoppingQuickInputTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun enterAndImeDoneAddWithSeparateQuantity() {
        val submissions = mutableListOf<Pair<String, String>>()
        rule.setContent {
            MaterialTheme {
                ShoppingQuickInput(true) { product, amount, saved ->
                    submissions.add(product to amount)
                    saved(true)
                }
            }
        }
        rule.onNodeWithTag("shopping_quick_name").performTextInput("Milk")
        rule.onNodeWithTag("shopping_quick_quantity").performClick()
        rule.onNodeWithTag("shopping_quick_quantity").performTextInput("2 l")
        rule.onNodeWithTag("shopping_quick_quantity").performKeyInput { pressKey(Key.Enter) }
        rule.onNodeWithTag("shopping_quick_name").performTextInput("Bread")
        rule.onNodeWithTag("shopping_quick_name").performImeAction()
        rule.runOnIdle { assertEquals(listOf("Milk" to "2 l", "Bread" to ""), submissions) }
    }

    @Test
    fun narrowLargeFontRowDoesNotJumpWhenEditingAndClearing() {
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                MaterialTheme {
                    Box(Modifier.width(300.dp)) {
                        ShoppingQuickInput(true) { _, _, saved -> saved(true) }
                    }
                }
            }
        }
        fun bounds(tag: String): Rect = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        fun assertAligned(expected: Rect) {
            for (tag in listOf("shopping_quick_name", "shopping_quick_quantity", "shopping_quick_add")) {
                val actual = bounds(tag)
                assertEquals(expected.top, actual.top, 1f)
                assertEquals(expected.bottom, actual.bottom, 1f)
            }
        }
        val empty = bounds("shopping_quick_name")
        assertAligned(empty)
        rule.onNodeWithTag("shopping_quick_name").performTextInput("Молоко")
        rule.onNodeWithTag("shopping_quick_quantity").performClick()
        rule.onNodeWithTag("shopping_quick_quantity").performTextInput("2 литра")
        assertAligned(empty)
        rule.onNodeWithTag("shopping_quick_add").performClick()
        assertAligned(empty)
    }
}
