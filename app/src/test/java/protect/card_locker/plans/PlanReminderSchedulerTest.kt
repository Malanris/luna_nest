package protect.card_locker.plans

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [30])
class PlanReminderSchedulerTest {
    @Test
    fun schedulesDeliversOnceAndCancelsADeletedReminder() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = NestPlansDb.get(context)
        val alarm = shadowOf(requireNotNull(context.getSystemService(AlarmManager::class.java)))
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val notifications = shadowOf(manager)
        val date = LocalDate.of(2028, 2, 29)
        val event = PlanDetails("Synthetic event", date, startMinute = 600, reminder = PlanReminder.TEN_MINUTES)
        val id = db.save(null, event)
        fun at(time: String) = Instant.parse("2028-02-29T${time}:00Z")
        fun run(time: String) = PlanReminderScheduler.reconcile(context, at(time), ZoneOffset.UTC)

        run("09:45")
        assertEquals(at("09:50").toEpochMilli(), requireNotNull(alarm.peekNextScheduledAlarm()).triggerAtTime)
        assertEquals(0, notifications.allNotifications.size)
        run("09:50")
        val notification = notifications.allNotifications.single()
        assertEquals(event.title, notification.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertNotEquals(event.title, requireNotNull(notification.publicVersion).extras.getCharSequence(Notification.EXTRA_TITLE))
        assertTrue(db.events().single { it.id == id }.reminderFired)
        manager.cancelAll()
        run("09:51")
        assertEquals(0, notifications.allNotifications.size)

        val later = db.save(null, event.copy(startMinute = 660))
        run("10:30")
        assertEquals(at("10:50").toEpochMilli(), requireNotNull(alarm.peekNextScheduledAlarm()).triggerAtTime)
        db.delete(later)
        run("10:31")
        assertNull(alarm.peekNextScheduledAlarm())
        db.delete(id)
    }
}
