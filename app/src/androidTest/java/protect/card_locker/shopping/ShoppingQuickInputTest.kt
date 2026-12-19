package protect.card_locker.shopping

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import protect.card_locker.R

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ShoppingQuickInputTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun enterAndImeDoneAddWithSeparateQuantity() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val name = ctx.getString(R.string.nest_shopping_quick_name)
        val quantity = ctx.getString(R.string.nest_shopping_quick_quantity)
        val submissions = mutableListOf<Pair<String, String>>()
        rule.setContent {
            MaterialTheme {
                ShoppingQuickInput(true) { product, amount, saved ->
                    submissions.add(product to amount)
                    saved(true)
                }
            }
        }
        rule.onNodeWithText(name).performTextInput("Milk")
        rule.onNodeWithText(quantity).performClick()
        rule.onNodeWithText(quantity).performTextInput("2 l")
        rule.onNodeWithText(quantity).performKeyInput { pressKey(Key.Enter) }
        rule.onNodeWithText(name).performTextInput("Bread")
        rule.onNodeWithText(name).performImeAction()
        rule.runOnIdle { assertEquals(listOf("Milk" to "2 l", "Bread" to ""), submissions) }
    }
}
