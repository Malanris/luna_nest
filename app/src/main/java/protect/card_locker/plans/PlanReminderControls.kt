package protect.card_locker.plans

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import protect.card_locker.R

@Composable
internal fun planReminderLabel(choice: PlanReminder?, allDay: Boolean): String =
    stringResource(when {
        choice == null -> R.string.nest_reminder_none
        allDay && choice == PlanReminder.AT_START -> R.string.nest_reminder_today_nine
        allDay && choice == PlanReminder.ONE_DAY -> R.string.nest_reminder_yesterday_nine
        else -> choice.label
    })

@Composable
internal fun PlanReminderPicker(allDay: Boolean, current: PlanReminder?, onSelect: (PlanReminder?) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(stringResource(R.string.nest_reminder_label), style = MaterialTheme.typography.labelLarge)
        Box(Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth().testTag("nest_plan_reminder")) {
                Text(planReminderLabel(current, allDay), Modifier.weight(1f))
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                (listOf(null) + PlanReminder.entries.filter { it.allowed(allDay) }).forEach { option ->
                    DropdownMenuItem(text = { Text(planReminderLabel(option, allDay)) }, onClick = {
                        menu = false
                        onSelect(option)
                    })
                }
            }
        }
        if (current != null) PlanReminderAccess()
    }
}

@Composable
internal fun PlanReminderAccess() {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var access by remember(context) { mutableStateOf(PlanReminderScheduler.notificationsAllowed(context)) }
    var exact by remember(context) { mutableStateOf(PlanReminderScheduler.exactAllowed(context)) }
    var prompted by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        access = PlanReminderScheduler.notificationsAllowed(context)
        PlanReminderScheduler.refresh(context)
    }
    DisposableEffect(context, owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                access = PlanReminderScheduler.notificationsAllowed(context)
                exact = PlanReminderScheduler.exactAllowed(context)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    if (!access) {
        Column(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.nest_reminder_permission_needed),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !prompted &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    prompted = true
                    request.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else openNotificationSettings(context)
            }) { Text(stringResource(R.string.nest_reminder_allow_notifications)) }
        }
    } else if (!exact && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Column(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.nest_reminder_inexact),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                launchSettings(context, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri(context)))
            }) { Text(stringResource(R.string.nest_reminder_allow_exact)) }
        }
    }
}

private fun packageUri(context: Context): Uri = Uri.fromParts("package", context.packageName, null)

private fun openNotificationSettings(context: Context) {
    val app = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    } else null
    if (app == null || !launchSettings(context, app)) {
        launchSettings(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context)))
    }
}

private fun launchSettings(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
}
