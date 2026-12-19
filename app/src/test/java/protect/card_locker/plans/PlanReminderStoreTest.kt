package protect.card_locker.plans

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PlanReminderStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val day = LocalDate.of(2028, 2, 29)

    @Test
    fun upgradePreservesExistingPlansAndDefaultsThemToNoReminder() {
        val name = "plan-reminders-migrate.db"
        context.deleteDatabase(name)
        object : SQLiteOpenHelper(context, name, null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL," +
                    "day INTEGER NOT NULL, start_min INTEGER, end_min INTEGER, place TEXT NOT NULL, note TEXT NOT NULL)")
                db.execSQL("CREATE INDEX events_by_day ON events(day, start_min)")
                db.execSQL("INSERT INTO events VALUES(42,'Appointment',?,600,660,'Library','Call first')",
                    arrayOf(day.toEpochDay()))
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unexpected upgrade")
        }.use { it.writableDatabase }
        NestPlansDb(context, name).use { db ->
            val old = PlanDetails("Appointment", day, 600, 660, "Library", "Call first")
            assertEquals(PlanEvent(42, old), db.events().single())
            db.save(42, old.copy(reminder = PlanReminder.ONE_HOUR))
            assertEquals(PlanReminder.ONE_HOUR, db.events().single().details.reminder)
        }
    }

    @Test
    fun firingPersistsAndOnlyScheduleChangesRearm() {
        val name = "plan-reminders-rearm.db"
        context.deleteDatabase(name)
        val plan = PlanDetails("Timed", day, 600, reminder = PlanReminder.TEN_MINUTES)
        val id = NestPlansDb(context, name).use { db ->
            db.save(null, plan).also { db.markReminderFired(it) }
        }
        NestPlansDb(context, name).use { db ->
            assertTrue(db.events().single().reminderFired)
            db.save(id, plan.copy(title = "Edited", note = "Metadata only"))
            assertTrue(db.events().single().reminderFired)
            db.save(id, plan.copy(startMinute = 630))
            assertFalse(db.events().single().reminderFired)
            assertEquals(PlanReminder.TEN_MINUTES, db.events().single().details.reminder)
            db.save(id, plan.copy(reminder = null))
            assertNull(db.events().single().details.reminder)
            db.delete(id)
            assertTrue(db.events().isEmpty())
        }
    }
}
