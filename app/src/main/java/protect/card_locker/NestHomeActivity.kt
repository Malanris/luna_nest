package protect.card_locker

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import protect.card_locker.preferences.Settings
import protect.card_locker.preferences.SettingsActivity

internal enum class NestSection(val label: Int, val icon: ImageVector, val background: Long, val ink: Long) {
    HOME(R.string.nest_home, Icons.Filled.Home, 0xFF30243F, 0xFFC9A8FF),
    CARDS(R.string.nest_cards, Icons.Filled.CreditCard, 0xFF30243F, 0xFFC9A8FF),
    SHOPPING(R.string.nest_shopping, Icons.Filled.ShoppingCart, 0xFF20372F, 0xFF8AD9AD),
    PLANS(R.string.nest_plans, Icons.Filled.Event, 0xFF28334B, 0xFFA9C5FF),
    TASKS(R.string.nest_tasks, Icons.Filled.TaskAlt, 0xFF3B2C29, 0xFFF0BD92)
}

class NestHomeActivity : CatimaAppCompatActivity() {
    private var section by mutableStateOf(NestSection.HOME)
    private var cardCount by mutableIntStateOf(-1)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        section = parseSection(savedInstanceState?.getString(KEY_SECTION) ?: intent.getStringExtra(KEY_SECTION))
        val view = ComposeView(this)
        view.setContent {
            NestTheme(this) {
                BackHandler(section != NestSection.HOME) { section = NestSection.HOME }
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                    bottomBar = { NestNavigation(section, ::select) }
                ) { padding ->
                    NestDashboard(section, cardCount, Modifier.padding(padding), ::select) {
                        startActivity(Intent(this, SettingsActivity::class.java))
                    }
                }
            }
        }
        setContentView(view)
        Utils.applyWindowInsets(view)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        section = parseSection(intent.getStringExtra(KEY_SECTION))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_SECTION, section.name)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            cardCount = withContext(Dispatchers.IO) {
                DBHelper(applicationContext).use { DBHelper.getLoyaltyCardCount(it.readableDatabase) }
            }
        }
    }

    private fun select(target: NestSection) {
        if (target == NestSection.CARDS) startActivity(Intent(this, MainActivity::class.java))
        else section = target
    }

    private fun parseSection(name: String?) =
        NestSection.entries.firstOrNull { it.name == name && it != NestSection.CARDS } ?: NestSection.HOME

    companion object {
        private const val KEY_SECTION = "dev.luna.nest.section"
        internal fun intentFor(context: Context, section: NestSection) =
            Intent(context, NestHomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(KEY_SECTION, section.name)
    }
}

@Composable
internal fun NestTheme(context: Context, content: @Composable () -> Unit) {
    val dark = Utils.isDarkModeEnabled(context)
    MaterialTheme(
        colorScheme = if (dark) darkColorScheme(
            primary = Color(0xFFC5A1FF),
            onPrimary = Color(0xFF2F164E),
            secondaryContainer = Color(0xFF6746A0),
            onSecondaryContainer = Color(0xFFF8EFFF),
            background = if (Settings(context).oledDark) Color.Black else Color(0xFF14121C),
            onBackground = Color(0xFFEEE8F7),
            surface = Color(0xFF25222F),
            onSurface = Color(0xFFEEE8F7),
            surfaceContainer = Color(0xFF1D1927),
            onSurfaceVariant = Color(0xFFAAA2B7),
            outlineVariant = Color(0xFF393342)
        ) else lightColorScheme(
            primary = Color(0xFF6746A0),
            onPrimary = Color.White,
            secondaryContainer = Color(0xFFEBDCFF),
            onSecondaryContainer = Color(0xFF33204B),
            background = Color(0xFFFBF7FF),
            onBackground = Color(0xFF251A33),
            surface = Color(0xFFF6EFFF),
            onSurface = Color(0xFF251A33),
            surfaceContainer = Color(0xFFF2E9FC),
            onSurfaceVariant = Color(0xFF5A4D68),
            outlineVariant = Color(0xFFD7C9E2)
        ),
        content = content
    )
}

@Composable
internal fun NestNavigation(selected: NestSection, onSelect: (NestSection) -> Unit) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        NavigationBar(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0)
        ) {
            NestSection.entries.forEach { section ->
                NavigationBarItem(
                    selected = selected == section,
                    onClick = { if (section != selected) onSelect(section) },
                    icon = { Icon(section.icon, contentDescription = null) },
                    label = { Text(stringResource(section.label), maxLines = 2) },
                    colors = NavigationBarItemDefaults.colors(
                        indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                        selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            }
        }
    }
}

@Composable
private fun NestDashboard(
    section: NestSection,
    cardCount: Int,
    modifier: Modifier,
    onSelect: (NestSection) -> Unit,
    onSettings: () -> Unit
) {
    val columns = if (LocalConfiguration.current.screenWidthDp >= 650) 4 else 2
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.nest_brand),
                    Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )
                IconButton(onClick = onSettings) {
                    Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings))
                }
            }
        }
        if (section == NestSection.HOME) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.nest_overview), style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(R.string.nest_offline), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            NestSection.entries.drop(1).forEach { tile ->
                item(key = tile.name) {
                    Card(
                        onClick = { onSelect(tile) },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(tile.background), contentColor = Color(tile.ink))
                    ) {
                        Column(Modifier.heightIn(min = 126.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(tile.icon, contentDescription = null, modifier = Modifier.size(22.dp))
                            Text(stringResource(tile.label), style = MaterialTheme.typography.titleMedium)
                            if (tile == NestSection.CARDS && cardCount >= 0) {
                                Text(cardCount.toString(), style = MaterialTheme.typography.headlineMedium)
                            } else {
                                Text(stringResource(if (tile == NestSection.CARDS) R.string.nest_local_cards else R.string.nest_coming))
                            }
                        }
                    }
                }
            }
        } else {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(section.label), style = MaterialTheme.typography.headlineSmall)
                        Text(stringResource(R.string.nest_not_ready), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
