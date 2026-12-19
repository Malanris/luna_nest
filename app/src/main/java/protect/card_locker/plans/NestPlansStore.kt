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
    val note: String = ""
) {
    val valid: Boolean
        get() = title.isNotBlank() && day in firstPlanDate..lastPlanDate &&
            (startMinute == null || startMinute in 0..1439) &&
            (endMinute == null || (startMinute != null && endMinute in 0..1439 && endMinute > startMinute))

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

internal data class PlanEvent(val id: Long, val details: PlanDetails)

internal fun planMonthDays(month: YearMonth, firstDay: DayOfWeek): List<List<LocalDate>> {
    val first = month.atDay(1)
    val offset = (first.dayOfWeek.value - firstDay.value + 7) % 7
    val slots = ((offset + month.lengthOfMonth() + 6) / 7) * 7
    return List(slots) { first.plusDays(it.toLong() - offset) }.chunked(7)
}

internal class NestPlansDb(context: Context, name: String = "nest-plans.db") :
    SQLiteOpenHelper(context.applicationContext, name, null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL," +
                "day INTEGER NOT NULL, start_min INTEGER, end_min INTEGER, place TEXT NOT NULL, note TEXT NOT NULL," +
                "CHECK(start_min IS NULL OR start_min BETWEEN 0 AND 1439)," +
                "CHECK(end_min IS NULL OR (start_min IS NOT NULL AND end_min BETWEEN 0 AND 1439 AND end_min > start_min)))"
        )
        db.execSQL("CREATE INDEX events_by_day ON events(day, start_min)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun events(): List<PlanEvent> = readableDatabase.rawQuery(
        "SELECT id, title, day, start_min, end_min, place, note FROM events ORDER BY day, start_min, id", null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(PlanEvent(cursor.getLong(0), PlanDetails(
                    title = cursor.getString(1),
                    day = LocalDate.ofEpochDay(cursor.getLong(2)),
                    startMinute = if (cursor.isNull(3)) null else cursor.getInt(3),
                    endMinute = if (cursor.isNull(4)) null else cursor.getInt(4),
                    place = cursor.getString(5),
                    note = cursor.getString(6)
                )))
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
        }
        if (id == null) return writableDatabase.insertOrThrow("events", null, values)
        if (writableDatabase.update("events", values, "id = ?", arrayOf(id.toString())) != 1) {
            throw SQLException("Event no longer exists")
        }
        return id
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

internal class NestPlansModel(application: Application) : AndroidViewModel(application) {
    private val db = NestPlansDb.get(application)
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(NestPlansState())
    val state = mutableState.asStateFlow()

    init { refresh() }

    fun refresh() = mutate({}, {})
    fun save(id: Long?, details: PlanDetails, done: (Boolean) -> Unit) =
        mutate(done) { save(id, details) }
    fun delete(id: Long, done: (Boolean) -> Unit) = mutate(done) { delete(id) }

    private fun mutate(done: (Boolean) -> Unit, operation: NestPlansDb.() -> Unit) {
        viewModelScope.launch {
            mutex.withLock {
                try {
                    mutableState.value = NestPlansState(events = withContext(Dispatchers.IO) {
                        db.operation()
                        db.events()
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
