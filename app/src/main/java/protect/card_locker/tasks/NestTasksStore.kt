package protect.card_locker.tasks

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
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

import protect.card_locker.family.NestLocalProfileGuard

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

internal data class FamilyMember(val id: Long, val name: String)
internal enum class TaskCommand { COMPLETE, REOPEN, SUBMIT, ACCEPT, RETURN }

internal data class NestTask(
    val id: Long, val details: TaskDetails, val doneAt: Long? = null,
    val owner: Long? = null, val assignee: Long? = null, val submittedAt: Long? = null
) {
    val done get() = doneAt != null
    val inReview get() = submittedAt != null && !done
    fun visibleTo(actor: Long?) = owner == null || owner == actor || (assignee != null && assignee == actor)
    fun editableBy(actor: Long?) = owner == null || owner == actor

    fun allows(actor: Long?, command: TaskCommand): Boolean = when (command) {
        TaskCommand.COMPLETE -> assignee == null && editableBy(actor) && !done
        TaskCommand.REOPEN -> editableBy(actor) && done
        TaskCommand.SUBMIT -> assignee != null && assignee == actor && !inReview && !done
        TaskCommand.ACCEPT, TaskCommand.RETURN -> owner != null && owner == actor && inReview
    }
}

internal enum class TaskSection { OVERDUE, TODAY, UPCOMING, NO_DATE }

internal fun taskSection(day: LocalDate?, today: LocalDate): TaskSection = when {
    day == null -> TaskSection.NO_DATE
    day < today -> TaskSection.OVERDUE
    day == today -> TaskSection.TODAY
    else -> TaskSection.UPCOMING
}

internal fun activeTaskSections(tasks: List<NestTask>, today: LocalDate): Map<TaskSection, List<NestTask>> =
    tasks.filterNot { it.done || it.inReview }
        .sortedWith(compareBy<NestTask> { it.details.due ?: LocalDate.MAX }
            .thenByDescending { it.details.priority.value }.thenByDescending { it.id })
        .groupBy { taskSection(it.details.due, today) }

internal class NestTasksDb(context: Context, filename: String = "nest-tasks.db") :
    SQLiteOpenHelper(context.applicationContext, filename, null, 4) {

    private val guard = NestLocalProfileGuard(context.applicationContext)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE tasks (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL," +
                "due_day INTEGER, priority INTEGER NOT NULL CHECK(priority IN (0,1,2))," +
                "note TEXT NOT NULL, done_at INTEGER, owner INTEGER, assignee INTEGER, submitted_at INTEGER)"
        )
        createFamily(db)
        initializePrimary(db)
        createTransfers(db)
    }

    private fun createFamily(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE task_family (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE)")
        db.execSQL("CREATE TABLE task_profile (id INTEGER PRIMARY KEY CHECK(id=1), member_id INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN owner INTEGER")
            db.execSQL("ALTER TABLE tasks ADD COLUMN assignee INTEGER")
            db.execSQL("ALTER TABLE tasks ADD COLUMN submitted_at INTEGER")
            createFamily(db)
        }
        if (oldVersion < 3) initializePrimary(db)
        if (oldVersion < 4) createTransfers(db)
    }

    private fun initializePrimary(db: SQLiteDatabase) {
        // Keep the first profile and its ID on upgrades: old tasks and reviews refer to it.
        val primary = db.rawQuery("SELECT id FROM task_family ORDER BY id LIMIT 1", null).use {
            if (it.moveToFirst()) it.getLong(0) else null
        } ?: db.insertOrThrow("task_family", null, ContentValues().apply { put("name", "") })
        db.insertWithOnConflict("task_profile", null, ContentValues().apply {
            put("id", 1)
            put("member_id", primary)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        db.update("tasks", ContentValues().apply { put("owner", primary) }, "owner IS NULL", null)
    }

    private fun createTransfers(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE task_primary (id INTEGER PRIMARY KEY CHECK(id=1), member_id INTEGER NOT NULL)")
        db.execSQL("INSERT INTO task_primary SELECT 1, MIN(id) FROM task_family")
        db.execSQL("CREATE TABLE imported_tasks (origin TEXT NOT NULL, account TEXT NOT NULL, family TEXT NOT NULL," +
            " remote_id TEXT NOT NULL, local_id INTEGER NOT NULL, PRIMARY KEY(origin,account,family,remote_id))")
    }

    fun primaryMember(): Long = readableDatabase.rawQuery("SELECT member_id FROM task_primary WHERE id=1", null)
        .use { if (it.moveToFirst()) it.getLong(0) else throw SQLException("No primary profile") }

    fun makePrimary() = writableDatabase.transaction {
        if (guard.restrictToPrimary()) throw SQLException("Sign out before changing primary profile")
        val id = currentMember()
        update("task_primary", ContentValues().apply { put("member_id", id) }, "id=1", null)
    }

    fun importSharedCopy(
        origin: String, account: String, family: String, taskId: String,
        expectedPrimary: Long, details: TaskDetails, completed: Boolean
    ): Boolean = writableDatabase.transaction {
        require(details.valid)
        check(primaryMember() == expectedPrimary)
        val args = arrayOf(origin, account, family, taskId)
        val match = "origin=? AND account=? AND family=? AND remote_id=?"
        rawQuery("SELECT local_id FROM imported_tasks WHERE $match", args).use { rows ->
            if (rows.moveToFirst()) {
                val local = rows.getLong(0)
                if (tasks().any { it.id == local }) return@transaction false
            }
        }
        val id = insertOrThrow("tasks", null, ContentValues().apply {
            put("title", details.title); put("due_day", details.due?.toEpochDay())
            put("priority", details.priority.value); put("note", details.note)
            put("owner", expectedPrimary)
            if (completed) put("done_at", System.currentTimeMillis())
        })
        insertWithOnConflict("imported_tasks", null, ContentValues().apply {
            put("origin", origin); put("account", account); put("family", family)
            put("remote_id", taskId); put("local_id", id)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        true
    }

    fun importedFrom(origin: String, account: String, family: String): Set<Long> =
        readableDatabase.rawQuery("SELECT local_id FROM imported_tasks WHERE origin=? AND account=? AND family=?",
            arrayOf(origin, account, family)).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }

    fun members(): List<FamilyMember> = readableDatabase.rawQuery("SELECT id,name FROM task_family ORDER BY id", null).use { c ->
        buildList { while (c.moveToNext()) add(FamilyMember(c.getLong(0), c.getString(1))) }
    }

    fun currentMember(): Long = if (guard.restrictToPrimary()) primaryMember() else readableDatabase.rawQuery("SELECT member_id FROM task_profile WHERE id=1", null)
        .use { if (it.moveToFirst()) it.getLong(0) else throw SQLException("No active profile") }

    fun addMember(name: String): Long = writableDatabase.transaction {
        if (name.isBlank() || name.trim().length > 60) throw SQLException("Invalid profile name")
        insertOrThrow("task_family", null, ContentValues().apply { put("name", name.trim()) })
    }

    fun selectMember(id: Long) = writableDatabase.transaction {
        if (guard.restrictToPrimary()) throw SQLException("Sign out before switching profiles")
        if (members().none { it.id == id }) throw SQLException("Unknown profile")
        writableDatabase.insertWithOnConflict("task_profile", null, ContentValues().apply {
            put("id", 1)
            put("member_id", id)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun tasks(): List<NestTask> = readableDatabase.rawQuery(
        "SELECT id, title, due_day, priority, note, done_at, owner, assignee, submitted_at FROM tasks ORDER BY id", null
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
                doneAt = if (cursor.isNull(5)) null else cursor.getLong(5),
                owner = if (cursor.isNull(6)) null else cursor.getLong(6),
                assignee = if (cursor.isNull(7)) null else cursor.getLong(7),
                submittedAt = if (cursor.isNull(8)) null else cursor.getLong(8)
            ))
        }
    }

    fun save(id: Long?, details: TaskDetails, assignee: Long? = null, expectedActor: Long? = null): Long = writableDatabase.transaction {
        require(details.valid)
        val actor = checkedActor(expectedActor)
        val previous = id?.let { key -> tasks().firstOrNull { it.id == key } ?: throw SQLException("Task not found") }
        if (previous != null && !previous.editableBy(actor)) throw SQLException("Task belongs to another profile")
        if (assignee != null && (assignee == actor || members().none { it.id == assignee })) {
            throw SQLException("Invalid assignee")
        }
        if (previous != null && (previous.inReview || previous.done) && assignee != previous.assignee) {
            throw SQLException("Reopen the task before changing its assignee")
        }
        val values = ContentValues().apply {
            put("title", details.title.trim())
            put("due_day", details.due?.toEpochDay())
            put("priority", details.priority.value)
            put("note", details.note.trim())
            put("owner", previous?.owner ?: actor)
            put("assignee", assignee)
        }
        if (id == null) insertOrThrow("tasks", null, values)
        else {
            if (update("tasks", values, "id = ?", arrayOf(id.toString())) != 1) throw SQLException("Task not found")
            id
        }
    }

    fun act(id: Long, command: TaskCommand, now: Long = System.currentTimeMillis(), expectedActor: Long? = null): Boolean =
        writableDatabase.transaction {
            val task = tasks().firstOrNull { it.id == id } ?: return@transaction false
            if (!task.allows(checkedActor(expectedActor), command)) return@transaction false
            val values = ContentValues().apply {
                when (command) {
                    TaskCommand.COMPLETE, TaskCommand.ACCEPT -> {
                        put("done_at", now)
                        putNull("submitted_at")
                    }
                    TaskCommand.SUBMIT -> put("submitted_at", now)
                    TaskCommand.REOPEN, TaskCommand.RETURN -> {
                        putNull("done_at")
                        putNull("submitted_at")
                    }
                }
            }
            update("tasks", values, "id = ?", arrayOf(id.toString())) == 1
        }

    fun setDone(id: Long, done: Boolean, now: Long = System.currentTimeMillis()) {
        act(id, if (done) TaskCommand.COMPLETE else TaskCommand.REOPEN, now)
    }

    fun delete(id: Long, expectedActor: Long? = null) {
        writableDatabase.transaction {
            val task = tasks().firstOrNull { it.id == id } ?: return@transaction
            if (!task.editableBy(checkedActor(expectedActor))) throw SQLException("Task belongs to another profile")
            delete("tasks", "id = ?", arrayOf(id.toString()))
        }
    }

    private fun checkedActor(expected: Long?): Long = currentMember().also {
        if (expected != null && it != expected) throw SQLException("Active profile changed")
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
    val error: Boolean = false,
    val members: List<FamilyMember> = emptyList(),
    val actor: Long? = null,
    val primary: Long? = null
) {
    val visible get() = tasks.filter { it.visibleTo(actor) }
    val activeCount get() = visible.count { !it.done }
}

internal class NestTasksModel(application: Application) : AndroidViewModel(application) {
    private val db = NestTasksDb.get(application)
    private val serial = Mutex()
    private val sessionObserver = NestLocalProfileGuard(application).observe { refresh() }
    private val mutableState = MutableStateFlow(NestTasksState())
    val state = mutableState.asStateFlow()

    init { refresh() }

    override fun onCleared() { sessionObserver.close(); super.onCleared() }

    fun refresh() = mutate({}, {})
    fun refreshAfterProfileChange(done: (Boolean) -> Unit) = mutate(done) {}
    fun makePrimary(done: (Boolean) -> Unit) = mutate(done) { makePrimary() }
    fun save(id: Long?, details: TaskDetails, assignee: Long?, expectedActor: Long? = null, done: (Boolean) -> Unit) =
        mutate(done) { save(id, details, assignee, expectedActor) }
    fun act(id: Long, command: TaskCommand, expectedActor: Long? = null) = mutate({}) {
        if (!act(id, command, expectedActor = expectedActor)) throw SQLException("Action not allowed")
    }
    fun addMember(name: String, done: (Boolean) -> Unit) = mutate(done) { addMember(name) }
    fun selectMember(id: Long) = mutate({}) { selectMember(id) }
    fun delete(id: Long, expectedActor: Long? = null, done: (Boolean) -> Unit) = mutate(done) {
        delete(id, expectedActor)
    }

    private fun mutate(done: (Boolean) -> Unit, operation: NestTasksDb.() -> Unit) {
        viewModelScope.launch {
            serial.withLock {
                try {
                    mutableState.value = withContext(Dispatchers.IO) {
                        db.operation()
                        NestTasksState(tasks = db.tasks(), loading = false, members = db.members(), actor = db.currentMember(), primary = db.primaryMember())
                    }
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
