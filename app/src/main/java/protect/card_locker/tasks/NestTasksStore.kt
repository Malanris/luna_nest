package protect.card_locker.tasks

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal val firstTaskDate: LocalDate = LocalDate.of(1900, 1, 1)
internal val lastTaskDate: LocalDate = LocalDate.of(2100, 12, 31)

internal enum class TaskPriority(val value: Int) {
    LOW(0), NORMAL(1), HIGH(2);

    companion object {
        fun read(value: Int) = entries.firstOrNull { it.value == value } ?: NORMAL
    }
}

internal data class TaskDetails(
    val title: String, val due: LocalDate? = null,
    val priority: TaskPriority = TaskPriority.NORMAL, val note: String = ""
) {
    val valid: Boolean get() = title.isNotBlank() && (due == null || due in firstTaskDate..lastTaskDate)
}

internal data class NestTask(val id: Long, val details: TaskDetails, val doneAt: Long? = null) {
    val done get() = doneAt != null
}

internal enum class TaskSection { OVERDUE, TODAY, UPCOMING, NO_DATE }

internal fun taskSection(day: LocalDate?, today: LocalDate): TaskSection = when {
    day == null -> TaskSection.NO_DATE
    day < today -> TaskSection.OVERDUE
    day == today -> TaskSection.TODAY
    else -> TaskSection.UPCOMING
}

internal fun activeTaskSections(tasks: List<NestTask>, today: LocalDate): Map<TaskSection, List<NestTask>> =
    tasks.filterNot { it.done }
        .sortedWith(compareBy<NestTask> { it.details.due ?: LocalDate.MAX }
            .thenByDescending { it.details.priority.value }.thenByDescending { it.id })
        .groupBy { taskSection(it.details.due, today) }

internal class NestTasksDb(context: Context, filename: String = "nest-tasks.db") :
    SQLiteOpenHelper(context.applicationContext, filename, null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE tasks (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL," +
                "due_day INTEGER, priority INTEGER NOT NULL CHECK(priority IN (0,1,2))," +
                "note TEXT NOT NULL, done_at INTEGER)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun tasks(): List<NestTask> = readableDatabase.rawQuery(
        "SELECT id, title, due_day, priority, note, done_at FROM tasks ORDER BY id", null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(NestTask(
                id = cursor.getLong(0),
                details = TaskDetails(
                    title = cursor.getString(1),
                    due = if (cursor.isNull(2)) null else LocalDate.ofEpochDay(cursor.getLong(2)),
                    priority = TaskPriority.read(cursor.getInt(3)),
                    note = cursor.getString(4)
                ),
                doneAt = if (cursor.isNull(5)) null else cursor.getLong(5)
            ))
        }
    }

    fun save(id: Long?, details: TaskDetails): Long {
        require(details.valid)
        val values = ContentValues().apply {
            put("title", details.title.trim())
            put("due_day", details.due?.toEpochDay())
            put("priority", details.priority.value)
            put("note", details.note.trim())
        }
        if (id == null) return writableDatabase.insertOrThrow("tasks", null, values)
        if (writableDatabase.update("tasks", values, "id = ?", arrayOf(id.toString())) != 1) {
            throw SQLException("Task no longer exists")
        }
        return id
    }

    fun setDone(id: Long, done: Boolean, now: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply { put("done_at", now.takeIf { done }) }
        val condition = if (done) "done_at IS NULL" else "done_at IS NOT NULL"
        writableDatabase.update("tasks", values, "id = ? AND $condition", arrayOf(id.toString()))
    }

    fun delete(id: Long) {
        writableDatabase.delete("tasks", "id = ?", arrayOf(id.toString()))
    }

    companion object {
        @Volatile private var instance: NestTasksDb? = null
        fun get(context: Context): NestTasksDb = instance ?: synchronized(this) {
            instance ?: NestTasksDb(context.applicationContext).also { instance = it }
        }
    }
}

internal data class NestTasksState(
    val tasks: List<NestTask> = emptyList(),
    val loading: Boolean = true,
    val error: Boolean = false
) {
    val activeCount get() = tasks.count { !it.done }
}

internal class NestTasksModel(application: Application) : AndroidViewModel(application) {
    private val db = NestTasksDb.get(application)
    private val serial = Mutex()
    private val mutableState = MutableStateFlow(NestTasksState())
    val state = mutableState.asStateFlow()

    init { refresh() }

    fun refresh() = mutate({}, {})
    fun save(id: Long?, details: TaskDetails, done: (Boolean) -> Unit) =
        mutate(done) { save(id, details) }
    fun setDone(id: Long, value: Boolean) = mutate({}) { setDone(id, value) }
    fun delete(id: Long, done: (Boolean) -> Unit) = mutate(done) { delete(id) }

    private fun mutate(done: (Boolean) -> Unit, operation: NestTasksDb.() -> Unit) {
        viewModelScope.launch {
            serial.withLock {
                try {
                    mutableState.value = NestTasksState(tasks = withContext(Dispatchers.IO) {
                        db.operation()
                        db.tasks()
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
