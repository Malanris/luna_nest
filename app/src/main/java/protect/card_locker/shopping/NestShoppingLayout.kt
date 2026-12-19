package protect.card_locker.shopping

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.preference.PreferenceManager
import protect.card_locker.R

internal enum class BoughtPosition(val preference: String) {
    LEFT("left"), RIGHT("right"), BOTTOM("bottom");

    companion object {
        fun read(value: String?) = entries.firstOrNull { it.preference == value } ?: RIGHT
    }
}

internal enum class ShoppingLayout { BOUGHT_LEFT, BOUGHT_RIGHT, STACKED, SLIDE_LEFT, SLIDE_RIGHT }

internal fun shoppingLayout(
    widthDp: Float,
    compactPosition: BoughtPosition,
    swapColumns: Boolean,
    usableSeparatePanes: Boolean = false
): ShoppingLayout = when {
    widthDp >= 600f || usableSeparatePanes ->
        if (swapColumns) ShoppingLayout.BOUGHT_LEFT else ShoppingLayout.BOUGHT_RIGHT
    compactPosition == BoughtPosition.BOTTOM -> ShoppingLayout.STACKED
    compactPosition == BoughtPosition.LEFT -> ShoppingLayout.SLIDE_LEFT
    else -> ShoppingLayout.SLIDE_RIGHT
}

internal data class ShoppingLayoutPreferences(val compact: BoughtPosition, val swap: Boolean) {
    companion object {
        fun read(context: Context, prefs: SharedPreferences): ShoppingLayoutPreferences =
            ShoppingLayoutPreferences(
                BoughtPosition.read(prefs.getString(context.getString(R.string.nest_key_shopping_bought_position), null)),
                prefs.getBoolean(context.getString(R.string.nest_key_shopping_swap_columns), false)
            )
    }
}

@Composable
internal fun rememberShoppingLayoutPreferences(): ShoppingLayoutPreferences {
    val context = LocalContext.current
    val prefs = remember(context) { PreferenceManager.getDefaultSharedPreferences(context) }
    var value by remember(context, prefs) { mutableStateOf(ShoppingLayoutPreferences.read(context, prefs)) }
    DisposableEffect(context, prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            value = ShoppingLayoutPreferences.read(context, prefs)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        value = ShoppingLayoutPreferences.read(context, prefs)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return value
}
