package protect.card_locker

import protect.card_locker.plans.PlanEvent
import protect.card_locker.plans.planDateLabel
import protect.card_locker.plans.planTimeLabel
import java.time.format.FormatStyle

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.shape.RoundedCornerShape
import protect.card_locker.preferences.Settings

internal enum class NestSection(val label: Int, val icon: ImageVector, val background: Long, val ink: Long) {
    HOME(R.string.nest_home, Icons.Filled.Home, 0xFF30243F, 0xFFC9A8FF),
    CARDS(R.string.nest_cards, Icons.Filled.CreditCard, 0xFF30243F, 0xFFC9A8FF),
    SHOPPING(R.string.nest_shopping, Icons.Filled.ShoppingCart, 0xFF20372F, 0xFF8AD9AD),
    PLANS(R.string.nest_plans, Icons.Filled.Event, 0xFF28334B, 0xFFA9C5FF),
    TASKS(R.string.nest_tasks, Icons.Filled.TaskAlt, 0xFF3B2C29, 0xFFF0BD92)
}

/** Launcher entry point; Cards and the dashboard use the same activity content. */
class NestHomeActivity : MainActivity() {
    override val opensNestHome: Boolean get() = true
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
                    modifier = Modifier.testTag("nest_nav_${section.name}"),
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
internal fun NestDashboard(
    section: NestSection,
    cardCount: Int,
    shoppingCount: Int?,
    planCount: Int?,
    taskCount: Int?,
    nextPlan: PlanEvent?,
    onUpcomingClick: () -> Unit,
    onSelect: (NestSection) -> Unit,
    shoppingContent: @Composable (Modifier) -> Unit,
    plansContent: @Composable (Modifier) -> Unit,
    tasksContent: @Composable (Modifier) -> Unit,
    cardsContent: (@Composable (Modifier) -> Unit)? = null,
    familyConnected: Boolean = false,
    onSettings: () -> Unit
) {
    val columns = if (LocalConfiguration.current.screenWidthDp >= 650) 4 else 2
    androidx.compose.material3.Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize()
    ) {
        Column {
            if (section == NestSection.HOME) {
                Row(
                    Modifier.fillMaxWidth().height(64.dp).padding(start = 20.dp, end = 8.dp).testTag("nest_home_header"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.nest_brand),
                        Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(onClick = onSettings, modifier = Modifier.testTag("nest_home_settings")) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings))
                    }
                }
            }
            if (section == NestSection.CARDS && cardsContent != null) {
                cardsContent(Modifier.weight(1f))
                return@Column
            }
            if (section == NestSection.SHOPPING) {
                shoppingContent(Modifier.weight(1f))
                return@Column
            }
            if (section == NestSection.PLANS) {
                plansContent(Modifier.weight(1f))
                return@Column
            }
            if (section == NestSection.TASKS) {
                tasksContent(Modifier.weight(1f))
                return@Column
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (section == NestSection.HOME) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.nest_overview), style = MaterialTheme.typography.headlineMedium)
                            Text(stringResource(if (familyConnected) R.string.nest_family_space_status else R.string.nest_offline),
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    item(key = "home-tiles") {
                        EqualHeightHomeTiles(columns, Modifier.fillMaxWidth()) {
                            NestSection.entries.drop(1).forEach { tile ->
                                Card(
                                    onClick = { onSelect(tile) },
                                    modifier = Modifier.testTag("nest_home_tile_${tile.name}"),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = CardDefaults.cardColors(containerColor = Color(tile.background), contentColor = Color(tile.ink))
                                ) {
                                    Column(Modifier.heightIn(min = 126.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(tile.icon, contentDescription = null, modifier = Modifier.size(22.dp))
                                        Text(stringResource(tile.label), style = MaterialTheme.typography.titleMedium)
                                        if (tile == NestSection.CARDS && cardCount >= 0) {
                                            Text(cardCount.toString(), style = MaterialTheme.typography.headlineMedium)
                                        } else if (tile == NestSection.SHOPPING && shoppingCount != null) {
                                            Text(shoppingCount.toString(), style = MaterialTheme.typography.headlineMedium)
                                            Text(stringResource(R.string.nest_shopping_to_buy))
                                        } else if (tile == NestSection.PLANS && planCount != null) {
                                            Text(planCount.toString(), style = MaterialTheme.typography.headlineMedium)
                                            Text(stringResource(R.string.nest_plans_today_events))
                                        } else if (tile == NestSection.TASKS && taskCount != null) {
                                            Text(taskCount.toString(), style = MaterialTheme.typography.headlineMedium)
                                            Text(stringResource(R.string.nest_tasks_to_do))
                                        } else if (!familyConnected) {
                                            Text(stringResource(R.string.nest_local_cards))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (nextPlan != null) {
                        item(key = "next-plan") {
                            Card(
                                onClick = onUpcomingClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
                            ) {
                                val details = nextPlan.details
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(stringResource(R.string.nest_plans_up_next), color = MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.labelLarge)
                                    Text(details.title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                                    Text(stringResource(R.string.nest_plans_summary,
                                        planDateLabel(details.day, FormatStyle.MEDIUM), planTimeLabel(details)),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                } else {
                    item {
                        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(stringResource(section.label), style = MaterialTheme.typography.headlineSmall)
                                Text(stringResource(R.string.nest_not_ready), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}
