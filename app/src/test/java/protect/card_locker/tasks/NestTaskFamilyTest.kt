package protect.card_locker.tasks

import android.app.Application
import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NestTaskFamilyTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun onlyExecutorSubmitsAndOnlyAssignerReviewsIncludingReturnAndResubmit() {
        val file = "task-family-review.db"
        context.deleteDatabase(file)
        val ids = NestTasksDb(context, file).use { db ->
            val owner = db.addMember("Alex")
            val executor = db.addMember("Sam")
            val other = db.addMember("Robin")
            val id = db.save(null, TaskDetails("Synthetic task"), executor)
            assertFalse(db.act(id, TaskCommand.SUBMIT))
            assertFalse(db.act(id, TaskCommand.COMPLETE))
            db.selectMember(other)
            assertFalse(db.tasks().single().visibleTo(other))
            assertFalse(db.act(id, TaskCommand.SUBMIT))
            db.selectMember(executor)
            assertThrows(SQLException::class.java) { db.delete(id) }
            assertTrue(db.act(id, TaskCommand.SUBMIT, 100))
            assertFalse(db.act(id, TaskCommand.ACCEPT))
            assertTrue(db.tasks().single().inReview)
            db.selectMember(owner)
            assertTrue(db.act(id, TaskCommand.RETURN))
            assertFalse(db.tasks().single().inReview)
            assertFalse(db.act(id, TaskCommand.ACCEPT))
            db.selectMember(executor)
            assertTrue(db.act(id, TaskCommand.SUBMIT, 200))
            db.selectMember(owner)
            listOf(owner, executor, id)
        }
        NestTasksDb(context, file).use { db ->
            val (owner, executor, id) = ids
            assertEquals(owner, requireNotNull(db.currentMember()))
            val pending = db.tasks().single()
            assertEquals(executor, requireNotNull(pending.assignee))
            assertTrue(pending.inReview)
            assertFalse(pending.done)
            assertTrue(db.act(id, TaskCommand.ACCEPT, 300))
            assertTrue(db.tasks().single().done)
            assertFalse(db.tasks().single().inReview)
            assertFalse(db.act(id, TaskCommand.ACCEPT))
        }
    }

    @Test
    fun v1RowsSurviveAndFirstProfileKeepsTheirOwnershipAndCompletion() {
        val file = "task-family-upgrade.db"
        context.deleteDatabase(file)
        object : SQLiteOpenHelper(context, file, null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE tasks (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL," +
                    "due_day INTEGER, priority INTEGER NOT NULL, note TEXT NOT NULL, done_at INTEGER)")
                db.execSQL("INSERT INTO tasks VALUES(12,'Existing',NULL,2,'Note',100)")
            }
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unexpected upgrade")
        }.use { it.writableDatabase }
        NestTasksDb(context, file).use { db ->
            assertEquals(NestTask(12, TaskDetails("Existing", priority = TaskPriority.HIGH, note = "Note"), 100),
                db.tasks().single())
            val first = db.addMember("Alex")
            val second = db.addMember("Sam")
            assertEquals(first, requireNotNull(db.tasks().single().owner))
            assertFalse(db.tasks().single().visibleTo(second))
            assertTrue(db.tasks().single().done)
        }
    }
}
