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
            val owner = db.currentMember()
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
            val primary = db.currentMember()
            assertEquals(NestTask(12, TaskDetails("Existing", priority = TaskPriority.HIGH, note = "Note"),
                doneAt = 100, owner = primary), db.tasks().single())
            val second = db.addMember("Sam")
            assertEquals(primary, db.currentMember())
            assertFalse(db.tasks().single().visibleTo(second))
            assertTrue(db.tasks().single().done)
        }
    }

    @Test
    fun primaryExistsBeforeAddingAnyoneAndCanAssignWithoutSwitching() {
        val file = "task-primary-default.db"
        context.deleteDatabase(file)
        NestTasksDb(context, file).use { db ->
            val primary = db.members().single().id
            assertEquals(primary, db.currentMember())
            val personal = db.save(null, TaskDetails("Personal"))
            val executor = db.addMember("Sam")
            assertEquals(primary, db.currentMember())
            val assigned = db.save(null, TaskDetails("Assigned"), executor)
            assertEquals(primary, db.currentMember())
            assertFalse(db.act(assigned, TaskCommand.SUBMIT))
            assertTrue(db.act(personal, TaskCommand.COMPLETE))
            val task = db.tasks().single { it.id == assigned }
            assertEquals(primary, task.owner)
            assertEquals(executor, task.assignee)
        }
    }

    @Test
    fun v2PrimaryIdentitySelectionAndPendingReviewsSurviveUpdate() {
        val file = "task-primary-migrate-v2.db"
        context.deleteDatabase(file)
        object : SQLiteOpenHelper(context, file, null, 2) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE task_family (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE)")
                db.execSQL("CREATE TABLE task_profile (id INTEGER PRIMARY KEY, member_id INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE tasks (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL," +
                    "due_day INTEGER, priority INTEGER NOT NULL,note TEXT NOT NULL, done_at INTEGER," +
                    "owner INTEGER, assignee INTEGER, submitted_at INTEGER)")
                db.execSQL("INSERT INTO task_family VALUES(3,'Alex'),(8,'Sam')")
                db.execSQL("INSERT INTO task_profile VALUES(1,8)")
                db.execSQL("INSERT INTO tasks VALUES(12,'Assigned',NULL,1,'',NULL,3,8,90)")
            }
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unexpected upgrade")
        }.use { it.writableDatabase }
        NestTasksDb(context, file).use { db ->
            assertEquals(listOf(FamilyMember(3, "Alex"), FamilyMember(8, "Sam")), db.members())
            assertEquals(8L, db.currentMember())
            val pending = db.tasks().single()
            assertEquals(3L, pending.owner)
            assertEquals(8L, pending.assignee)
            assertTrue(pending.inReview)
            assertFalse(db.act(pending.id, TaskCommand.ACCEPT))
            db.selectMember(3)
            assertTrue(db.act(pending.id, TaskCommand.ACCEPT))
        }
    }

    @Test
    fun changingPrimaryDoesNotMoveExistingAssignmentsAndRestrictsSwitchingWithSession() {
        val file = "task-promote-profile.db"
        context.deleteDatabase(file)
        val prefs = context.getSharedPreferences("nest_family_vault_v1", Context.MODE_PRIVATE)
        val (wife, self) = NestTasksDb(context, file).use { db ->
            val oldPrimary = db.currentMember()
            val me = db.addMember("Self")
            db.save(null, TaskDetails("Old owner's task"), me)
            db.selectMember(me)
            db.makePrimary()
            assertEquals(me, db.primaryMember())
            assertEquals(oldPrimary, db.tasks().single().owner)
            db.selectMember(oldPrimary)
            oldPrimary to me
        }
        try {
            prefs.edit().putString("session:v1", "fixture").commit()
            NestTasksDb(context, file).use { db ->
                assertEquals(self, db.currentMember())
                assertEquals(self, db.primaryMember())
                assertThrows(SQLException::class.java) { db.selectMember(wife) }
                assertThrows(SQLException::class.java) { db.makePrimary() }
                assertThrows(SQLException::class.java) {
                    db.save(null, TaskDetails("Stale actor draft"), expectedActor = wife)
                }
                assertEquals(wife, db.tasks().single().owner)
                assertEquals(self, db.tasks().single().assignee)
            }
        } finally {
            prefs.edit().remove("session:v1").commit()
        }
        NestTasksDb(context, file).use { assertEquals(wife, it.currentMember()) }
    }
}
