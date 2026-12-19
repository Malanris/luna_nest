package protect.card_locker.compose.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import protect.card_locker.NestTheme

/** Legacy card views also use the same palette as the dashboard. */
@Composable
fun CatimaTheme(content: @Composable () -> Unit) {
    NestTheme(LocalContext.current, content)
}
