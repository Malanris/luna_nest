package protect.card_locker.familytasks

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import org.json.JSONObject
import java.time.LocalDate

/** Routing metadata remains readable for authorization; task contents are never stored unencrypted here. */
internal data class SharedTaskEnvelope(
    val opId: String,
    val taskId: String,
    val ownerId: String,
    val assigneeId: String?,
    val status: String,
    val deleted: Boolean,
    val ciphertext: String,
    val version: Long
) {
    fun aad(familyId: String): ByteArray = org.json.JSONArray()
        .put("luna-nest/family-task/v1").put(familyId).put(opId).put(taskId).put(ownerId)
        .put(assigneeId ?: JSONObject.NULL).put(status).put(deleted).put(version)
        .toString().toByteArray(Charsets.UTF_8)
}

internal data class SharedTaskDetails(
    val title: String,
    val note: String = "",
    val due: LocalDate? = null,
    val priority: String = "normal"
) {
    fun encode(): ByteArray = JSONObject()
        .put("title", title).put("note", note).put("due", due?.toString() ?: JSONObject.NULL)
        .put("priority", priority).toString().toByteArray(Charsets.UTF_8)

    companion object {
        fun decode(bytes: ByteArray): SharedTaskDetails = JSONObject(bytes.toString(Charsets.UTF_8)).let {
            SharedTaskDetails(it.getString("title"), it.optString("note"),
                if (it.isNull("due")) null else LocalDate.parse(it.getString("due")), it.optString("priority", "normal"))
        }
    }
}

internal data class SharedTaskScope(val server: String, val accountId: String, val familyId: String) {
    val args get() = arrayOf(server, accountId, familyId)
    fun content() = ContentValues().apply {
        put("server", server); put("account", accountId); put("family", familyId)
    }
}

internal data class QueuedTask(val envelope: SharedTaskEnvelope, val blocked: Boolean)
internal data class SharedTaskProjection(val tasks: List<SharedTaskEnvelope>, val queue: List<QueuedTask>)

internal class NestSharedTasksStore(context: Context, file: String = "nest-family-tasks.db") :
    SQLiteOpenHelper(context.applicationContext, file, null, 2) {

    private val where = "server=? AND account=? AND family=?"
    private val envelopeColumns = "op_id,task_id,owner_id,assignee_id,status,deleted,ciphertext,version"

    override fun onCreate(db: SQLiteDatabase) {
        val scope = "server TEXT NOT NULL, account TEXT NOT NULL, family TEXT NOT NULL"
        val envelope = "op_id TEXT NOT NULL,task_id TEXT NOT NULL,owner_id TEXT NOT NULL,assignee_id TEXT," +
            "status TEXT NOT NULL,deleted INTEGER NOT NULL,ciphertext TEXT NOT NULL,version INTEGER NOT NULL"
        db.execSQL("CREATE TABLE snapshots ($scope,$envelope,PRIMARY KEY(server,account,family,task_id))")
        db.execSQL("CREATE TABLE outbox ($scope,$envelope,blocked INTEGER NOT NULL DEFAULT 0," +
            "PRIMARY KEY(server,account,family,task_id),UNIQUE(server,account,family,op_id))")
        db.execSQL("CREATE TABLE cursors ($scope,cursor INTEGER NOT NULL,PRIMARY KEY(server,account,family))")
        createUploads(db)
    }

    private fun createUploads(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE uploads (server TEXT NOT NULL, account TEXT NOT NULL, family TEXT NOT NULL," +
            " local_id INTEGER NOT NULL, task_id TEXT NOT NULL, PRIMARY KEY(server,account,family,local_id))")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion == 1 && newVersion == 2)
        createUploads(db)
    }

    fun uploaded(scope: SharedTaskScope): Set<Long> = readableDatabase
        .rawQuery("SELECT local_id FROM uploads WHERE $where", scope.args).use { c ->
            buildSet { while (c.moveToNext()) add(c.getLong(0)) }
        }

    fun localSource(scope: SharedTaskScope, taskId: String): Long? = readableDatabase
        .rawQuery("SELECT local_id FROM uploads WHERE $where AND task_id=?", scope.args + taskId)
        .use { if (it.moveToFirst()) it.getLong(0) else null }

    fun enqueueCopy(scope: SharedTaskScope, localId: Long, item: SharedTaskEnvelope): Boolean =
        writableDatabase.transaction {
            val receipt = scope.content().apply { put("local_id", localId); put("task_id", item.taskId) }
            if (insertWithOnConflict("uploads", null, receipt, SQLiteDatabase.CONFLICT_IGNORE) < 0) {
                return@transaction false
            }
            insertOrThrow("outbox", null, scope.values(item))
            true
        }

    fun cursor(scope: SharedTaskScope): Long = readableDatabase.rawQuery("SELECT cursor FROM cursors WHERE $where", scope.args)
        .use { if (it.moveToFirst()) it.getLong(0) else 0L }

    fun projection(scope: SharedTaskScope): SharedTaskProjection = readableDatabase.transaction {
        SharedTaskProjection(
            rawQuery("SELECT $envelopeColumns FROM snapshots WHERE $where", scope.args).use { c ->
                buildList { while (c.moveToNext()) add(c.envelope()) }
            },
            rawQuery("SELECT $envelopeColumns,blocked FROM outbox WHERE $where ORDER BY rowid", scope.args).use { c ->
                buildList { while (c.moveToNext()) add(QueuedTask(c.envelope(), c.getInt(8) != 0)) }
            }
        )
    }

    fun enqueue(scope: SharedTaskScope, item: SharedTaskEnvelope) {
        writableDatabase.insertOrThrow("outbox", null, scope.values(item))
    }

    fun acknowledge(scope: SharedTaskScope, item: SharedTaskEnvelope) = writableDatabase.transaction {
        store(scope, item)
        delete("outbox", "$where AND op_id=?", scope.args + item.opId)
    }

    fun block(scope: SharedTaskScope, op: String) {
        writableDatabase.update("outbox", ContentValues().apply { put("blocked", 1) },
            "$where AND op_id=?", scope.args + op)
    }

    fun dropBlocked(scope: SharedTaskScope, op: String) = writableDatabase.transaction {
        delete("uploads", "$where AND task_id IN (SELECT task_id FROM outbox WHERE $where AND op_id=? AND blocked=1)",
            scope.args + scope.args + op)
        delete("outbox", "$where AND op_id=? AND blocked=1", scope.args + op)
    }

    fun applyPage(scope: SharedTaskScope, items: List<SharedTaskEnvelope>, nextCursor: Long) =
        writableDatabase.transaction {
            require(nextCursor >= cursor(scope))
            items.forEach { store(scope, it) }
            insertWithOnConflict("cursors", null, scope.content().apply { put("cursor", nextCursor) },
                SQLiteDatabase.CONFLICT_REPLACE)
        }

    private fun SQLiteDatabase.store(scope: SharedTaskScope, item: SharedTaskEnvelope) {
        val previous = rawQuery("SELECT version FROM snapshots WHERE $where AND task_id=?", scope.args + item.taskId)
            .use { if (it.moveToFirst()) it.getLong(0) else 0 }
        if (previous < item.version) insertWithOnConflict("snapshots", null, scope.values(item), SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun SharedTaskScope.values(e: SharedTaskEnvelope) = content().apply {
        put("op_id", e.opId); put("task_id", e.taskId); put("owner_id", e.ownerId)
        put("assignee_id", e.assigneeId); put("status", e.status); put("deleted", e.deleted)
        put("ciphertext", e.ciphertext); put("version", e.version)
    }

    private fun Cursor.envelope() = SharedTaskEnvelope(
        getString(0), getString(1), getString(2), getString(3), getString(4), getInt(5) != 0, getString(6), getLong(7)
    )

    companion object {
        @Volatile private var instance: NestSharedTasksStore? = null
        fun get(context: Context): NestSharedTasksStore = instance ?: synchronized(this) {
            instance ?: NestSharedTasksStore(context).also { instance = it }
        }
    }
}
