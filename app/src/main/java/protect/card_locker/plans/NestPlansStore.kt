package protect.card_locker.plans

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal val firstPlanDate: LocalDate = LocalDate.of(1900, 1, 1)
internal val lastPlanDate: LocalDate = LocalDate.of(2100, 12, 31)

internal data class PlanDetails(
    val title: String,
    val day: LocalDate,
    val startMinute: Int? = null,
    val endMinute: Int? = null,
    val place: String = "",
    val note: String = "",
    val reminder: PlanReminder? = null
) {
    val valid: Boolean
        get() = title.isNotBlank() && day in firstPlanDate..lastPlanDate &&
            (startMinute == null || startMinute in 0..1439) &&
            (endMinute == null || (startMinute != null && endMinute in 0..1439 && endMinute > startMinute)) &&
            (reminder == null || reminder.allowed(startMinute == null))

    fun isUpcoming(now: LocalDateTime): Boolean {
        val today = now.toLocalDate()
        if (day != today) return day > today
        val minute = now.hour * 60 + now.minute
        return when {
            endMinute != null -> minute < endMinute
            startMinute != null -> minute <= startMinute
            else -> true
        }
    }
}

internal data class PlanEvent(val id: Long, val details: PlanDetails, val reminderFired: Boolean = false)

internal fun planMonthDays(month: YearMonth, firstDay: DayOfWeek): List<List<LocalDate>> {
    val first = month.atDay(1)
    val offset = (first.dayOfWeek.value - firstDay.value + 7) % 7
    val slots = ((offset + month.lengthOfMonth() + 6) / 7) * 7
    return List(slots) { first.plusDays(it.toLong() - offset) }.chunked(7)
}

internal class NestPlansDb(context: Context, name: String = "nest-plans.db") :
    SQLiteOpenHelper(context.applicationContext, name, null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL," +
                "day INTEGER NOT NULL, start_min INTEGER, end_min INTEGER, place TEXT NOT NULL, note TEXT NOT NULL," +
                "reminder_min INTEGER, reminder_fired INTEGER NOT NULL DEFAULT 0," +
                "CHECK(start_min IS NULL OR start_min BETWEEN 0 AND 1439)," +
                "CHECK(end_min IS NULL OR (start_min IS NOT NULL AND end_min BETWEEN 0 AND 1439 AND end_min > start_min)))"
        )
        db.execSQL("CREATE INDEX events_by_day ON events(day, start_min)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE events ADD COLUMN reminder_min INTEGER")
            db.execSQL("ALTER TABLE events ADD COLUMN reminder_fired INTEGER NOT NULL DEFAULT 0")
        }
    }

    fun events(): List<PlanEvent> = readableDatabase.rawQuery(
        "SELECT id, title, day, start_min, end_min, place, note, reminder_min, reminder_fired FROM events ORDER BY day, start_min, id", null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(PlanEvent(cursor.getLong(0), PlanDetails(
                    title = cursor.getString(1),
                    day = LocalDate.ofEpochDay(cursor.getLong(2)),
                    startMinute = if (cursor.isNull(3)) null else cursor.getInt(3),
                    endMinute = if (cursor.isNull(4)) null else cursor.getInt(4),
                    place = cursor.getString(5),
                    note = cursor.getString(6),
                    reminder = if (cursor.isNull(7)) null else PlanReminder.fromMinutes(cursor.getInt(7))
                ), reminderFired = cursor.getInt(8) != 0))
            }
        }
    }

    fun save(id: Long?, details: PlanDetails): Long {
        require(details.valid)
        val values = ContentValues().apply {
            put("title", details.title.trim())
            put("day", details.day.toEpochDay())
            put("start_min", details.startMinute)
            put("end_min", details.endMinute)
            put("place", details.place.trim())
            put("note", details.note.trim())
            put("reminder_min", details.reminder?.minutes)
        }
        if (id == null) return writableDatabase.insertOrThrow("events", null, values)
        // Preserve the fired flag when editing metadata only; re-arm only for a changed reminder schedule.
        val db = writableDatabase
        db.beginTransaction()
        try {
            val changed = db.rawQuery(
                "SELECT 1 FROM events WHERE id = ? AND (day != CAST(? AS INTEGER)" +
                    " OR COALESCE(start_min,-1) != CAST(? AS INTEGER)" +
                    " OR COALESCE(reminder_min,-1) != CAST(? AS INTEGER))",
                arrayOf(id.toString(), details.day.toEpochDay().toString(), (details.startMinute ?: -1).toString(),
                    (details.reminder?.minutes ?: -1).toString())
            ).use { it.moveToFirst() }
            if (changed) values.put("reminder_fired", 0)
            if (db.update("events", values, "id = ?", arrayOf(id.toString())) != 1) {
                throw SQLException("Event no longer exists")
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return id
    }

    fun markReminderFired(id: Long) {
        writableDatabase.update("events", ContentValues().apply { put("reminder_fired", 1) },
            "id = ? AND reminder_min IS NOT NULL", arrayOf(id.toString()))
    }

    fun delete(id: Long) {
        writableDatabase.delete("events", "id = ?", arrayOf(id.toString()))
    }

    companion object {
        @Volatile private var instance: NestPlansDb? = null
        fun get(context: Context): NestPlansDb = instance ?: synchronized(this) {
            instance ?: NestPlansDb(context.applicationContext).also { instance = it }
        }
    }
}

internal data class NestPlansState(
    val events: List<PlanEvent> = emptyList(),
    val loading: Boolean = true,
    val error: Boolean = false
)

internal interface NestPlanActions {
    fun refresh()
    fun save(id: Long?, details: PlanDetails, done: (Boolean) -> Unit)
    fun delete(id: Long, done: (Boolean) -> Unit)
}

internal class NestPlansModel(application: Application) : AndroidViewModel(application), NestPlanActions {
    private val db = NestPlansDb.get(application)
    private val context = application.applicationContext
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(NestPlansState())
    val state = mutableState.asStateFlow()

    init { refresh() }

    override fun refresh() = mutate({}, {})
    override fun save(id: Long?, details: PlanDetails, done: (Boolean) -> Unit) =
        mutate(done) {
            val savedId = save(id, details)
            PlanReminderScheduler.eventChanged(context, savedId)
        }
    override fun delete(id: Long, done: (Boolean) -> Unit) = mutate(done) {
        delete(id)
        PlanReminderScheduler.eventChanged(context, id)
    }

    private fun mutate(done: (Boolean) -> Unit, operation: NestPlansDb.() -> Unit) {
        viewModelScope.launch {
            mutex.withLock {
                try {
                    mutableState.value = NestPlansState(events = withContext(Dispatchers.IO) {
                        synchronized(planReminderLock) {
                            db.operation()
                            db.events()
                        }
                    }, loading = false)
                    done(true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: SQLException) {
                    mutableState.update { it.copy(loading = false, error = true) }
                    done(false)
                }
            }
        }
    }
}
