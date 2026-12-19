package protect.card_locker.plans

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.SQLException
import android.net.Uri
import android.os.Build
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.concurrent.Executors
import protect.card_locker.NestHomeActivity
import protect.card_locker.R

internal const val OPEN_PLAN_REMINDER = "dev.luna.nest.action.OPEN_PLAN_REMINDER"
internal const val PLAN_DAY_EXTRA = "dev.luna.nest.extra.PLAN_EPOCH_DAY"
private const val WAKE_REMINDERS = "dev.luna.nest.action.WAKE_PLAN_REMINDERS"
private const val CHANNEL_ID = "nest_plan_reminders"
private const val NOTIFICATION_ID = 408
internal val planReminderLock = Any()

internal object PlanReminderScheduler {
    private val io = Executors.newSingleThreadExecutor()

    fun refresh(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        io.execute {
            try {
                reconcile(app)
            } catch (_: SQLException) {
                Log.w("NestPlanReminder", "Unable to read reminders")
            } finally {
                done()
            }
        }
    }

    // Called after the SQLite mutation while holding planReminderLock.
    fun eventChanged(context: Context, eventId: Long) {
        NotificationManagerCompat.from(context).cancel(tag(eventId), NOTIFICATION_ID)
        refresh(context)
    }

    fun notificationsAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(CHANNEL_ID)
                ?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun exactAllowed(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    internal fun reconcile(context: Context, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()) =
        synchronized(planReminderLock) { reconcileLocked(context, now, zone) }

    private fun reconcileLocked(context: Context, now: Instant, zone: ZoneId) {
        val alarm = context.getSystemService(AlarmManager::class.java) ?: return
        val wake = Intent(context, PlanReminderReceiver::class.java).setAction(WAKE_REMINDERS)
        val pending = PendingIntent.getBroadcast(context, 0, wake, PendingIntent.FLAG_IMMUTABLE) ?: return
        if (!notificationsAllowed(context)) {
            alarm.cancel(pending)
            return
        }
        ensureChannel(context)
        val db = NestPlansDb.get(context)
        val queue = planReminderQueue(db.events(), now, zone)
        for (event in queue.due) {
            if (postIfAllowed(context, event)) db.markReminderFired(event.id)
        }
        val time = queue.next?.toEpochMilli()
        if (time == null) {
            alarm.cancel(pending)
            return
        }
        if (exactAllowed(context)) {
            try {
                alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, pending)
                return
            } catch (_: SecurityException) {
                // The user can revoke exact-alarm access between the check and scheduling.
            }
        }
        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, pending)
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID,
                context.getString(R.string.nest_reminder_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.nest_reminder_channel_description)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            }
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    @SuppressLint("MissingPermission") // notificationsAllowed checks Android 13 permission and notification state.
    private fun postIfAllowed(context: Context, event: PlanEvent): Boolean {
        if (!notificationsAllowed(context)) return false
        val day = event.details.day.toEpochDay()
        val open = Intent(context, NestHomeActivity::class.java).setAction(OPEN_PLAN_REMINDER)
            .setData(Uri.parse("lunanest://plan-reminder/${event.id}"))
            .putExtra(PLAN_DAY_EXTRA, day)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val tap = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val generic = context.getString(R.string.nest_reminder_private_title)
        val public = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nest_reminder)
            .setContentTitle(generic)
            .build()
        val time = event.details.startMinute
        val scheduledDate = Date.from(event.details.day.atStartOfDay().plusMinutes((time ?: 0).toLong())
            .atZone(ZoneId.systemDefault()).toInstant())
        val summary = context.getString(R.string.nest_plans_summary,
            DateFormat.getMediumDateFormat(context).format(scheduledDate),
            if (time == null) context.getString(R.string.nest_plans_all_day)
            else DateFormat.getTimeFormat(context).format(scheduledDate)
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nest_reminder)
            .setContentTitle(event.details.title)
            .setContentText(summary)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(tag(event.id), NOTIFICATION_ID, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun tag(id: Long) = "nest-plan-reminder-$id"
}

class PlanReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            WAKE_REMINDERS, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                val result = goAsync()
                PlanReminderScheduler.refresh(context) { result.finish() }
            }
        }
    }
}
