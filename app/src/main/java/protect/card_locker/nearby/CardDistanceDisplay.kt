package protect.card_locker.nearby

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import android.widget.TextView
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

/** A device-wide presentation preference only; never affects nearby search or sorting. */
internal const val SHOW_CARD_DISTANCE = "show_card_distance"

internal object CardDistanceDisplay {
    private fun prefs(context: Context) = context.getSharedPreferences(NEARBY_PREFS, Context.MODE_PRIVATE)

    fun isShown(context: Context): Boolean = prefs(context).getBoolean(SHOW_CARD_DISTANCE, true)

    fun setShown(context: Context, shown: Boolean) {
        prefs(context).edit().putBoolean(SHOW_CARD_DISTANCE, shown).apply()
    }

    fun reserveLine(state: CardsNearbyState, shown: Boolean): Boolean =
        shown && state.enabled && state.permission

    /** Invisible keeps the same measured one-line space until a result is available. */
    @JvmStatic
    fun bind(view: TextView, label: String?, reserve: Boolean) {
        val text = if (reserve) label.orEmpty() else ""
        if (view.text.toString() != text) view.text = text
        val visibility = when {
            !reserve -> View.GONE
            label == null -> View.INVISIBLE
            else -> View.VISIBLE
        }
        if (view.visibility != visibility) view.visibility = visibility
    }
}

@Composable
internal fun rememberShowCardDistance(): Boolean {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { context.getSharedPreferences(NEARBY_PREFS, Context.MODE_PRIVATE) }
    var shown by remember(prefs) { mutableStateOf(CardDistanceDisplay.isShown(context)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == SHOW_CARD_DISTANCE) shown = CardDistanceDisplay.isShown(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        shown = CardDistanceDisplay.isShown(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return shown
}
