package protect.card_locker.familyrecords

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import protect.card_locker.familytasks.SharedTaskScope

internal data class RecordQueueEntry(val envelope: RecordEnvelope, val blocked: Boolean)
internal data class FamilyRecordProjection(val snapshots: List<RecordEnvelope>, val queue: List<RecordQueueEntry>)

/** Holds ciphertext only. The batch is committed atomically before an offline edit is reported saved. */
internal class FamilyRecordStore(context: Context, file: String = "nest-family-records.db") :
    SQLiteOpenHelper(context.applicationContext, file, null, 2) {
    private val where = "server=? AND account=? AND family=?"
    private val columns = "op_id,record_id,kind,actor_id,version,deleted,ciphertext,sequence"

    override fun onCreate(db: SQLiteDatabase) {
        val scope = "server TEXT NOT NULL,account TEXT NOT NULL,family TEXT NOT NULL"
        val payload = "op_id TEXT NOT NULL,record_id TEXT NOT NULL,kind TEXT NOT NULL,actor_id TEXT NOT NULL," +
            "version INTEGER NOT NULL,deleted INTEGER NOT NULL,ciphertext TEXT NOT NULL,sequence INTEGER NOT NULL"
        db.execSQL("CREATE TABLE snapshots ($scope,$payload,PRIMARY KEY(server,account,family,record_id))")
        db.execSQL("CREATE TABLE outbox ($scope,$payload,blocked INTEGER NOT NULL DEFAULT 0," +
            "PRIMARY KEY(server,account,family,record_id),UNIQUE(server,account,family,op_id))")
        db.execSQL("CREATE TABLE activated ($scope, PRIMARY KEY(server,account,family))")
        db.execSQL("CREATE TABLE cursors ($scope,cursor INTEGER NOT NULL,PRIMARY KEY(server,account,family))")
        createPantryCursor(db)
    }

    private fun createPantryCursor(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE pantry_cursors (server TEXT NOT NULL,account TEXT NOT NULL,family TEXT NOT NULL," +
            "cursor INTEGER NOT NULL,PRIMARY KEY(server,account,family))")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        require(oldVersion == 1 && newVersion == 2)
        createPantryCursor(db)
    }

    fun pantryAvailable(scope: SharedTaskScope): Boolean = readableDatabase
        .rawQuery("SELECT 1 FROM pantry_cursors WHERE $where", scope.args).use { it.moveToFirst() }

    fun projection(scope: SharedTaskScope): FamilyRecordProjection = readableDatabase.transaction {
        FamilyRecordProjection(rawQuery("SELECT $columns FROM snapshots WHERE $where", scope.args).use { c ->
            buildList { while (c.moveToNext()) add(c.record()) }
        }, rawQuery("SELECT $columns,blocked FROM outbox WHERE $where ORDER BY rowid", scope.args).use { c ->
            buildList { while (c.moveToNext()) add(RecordQueueEntry(c.record(), c.getInt(8) != 0)) }
        })
    }

    fun enqueue(scope: SharedTaskScope, records: List<RecordEnvelope>) = writableDatabase.transaction {
        records.forEach { value -> insertOrThrow("outbox", null, values(scope, value)) }
    }

    fun activated(scope: SharedTaskScope): Boolean = readableDatabase
        .rawQuery("SELECT 1 FROM activated WHERE $where", scope.args).use { it.moveToFirst() }

    fun activate(scope: SharedTaskScope, seed: List<RecordEnvelope>) = writableDatabase.transaction {
        if (activated(scope)) return@transaction
        seed.forEach { value -> insertOrThrow("outbox", null, values(scope, value)) }
        insertOrThrow("activated", null, scope.content())
    }

    private fun cursorTable(pantry: Boolean) = if (pantry) "pantry_cursors" else "cursors"

    fun cursor(scope: SharedTaskScope, pantry: Boolean = false): Long = readableDatabase
        .rawQuery("SELECT cursor FROM ${cursorTable(pantry)} WHERE $where", scope.args)
        .use { if (it.moveToFirst()) it.getLong(0) else 0L }

    fun acknowledge(scope: SharedTaskScope, e: RecordEnvelope) = writableDatabase.transaction {
        store(scope, e)
        delete("outbox", "$where AND op_id=?", scope.args + e.op)
    }

    fun applyPage(scope: SharedTaskScope, entries: List<RecordEnvelope>, next: Long, pantry: Boolean = false) =
        writableDatabase.transaction {
            require(next >= cursor(scope, pantry) && entries.all { it.kind.isPantry == pantry })
            entries.forEach { e -> store(scope, e) }
            insertWithOnConflict(cursorTable(pantry), null, scope.content().apply { put("cursor", next) },
                SQLiteDatabase.CONFLICT_REPLACE)
        }

    fun flag(scope: SharedTaskScope, op: String) {
        writableDatabase.update("outbox", ContentValues().apply { put("blocked", 1) }, "$where AND op_id=?", scope.args + op)
    }

    fun dropPending(scope: SharedTaskScope, op: String) {
        writableDatabase.delete("outbox", "$where AND op_id=?", scope.args + op)
    }

    fun discard(scope: SharedTaskScope, op: String) {
        writableDatabase.delete("outbox", "$where AND op_id=? AND blocked=1", scope.args + op)
    }

    private fun SQLiteDatabase.store(scope: SharedTaskScope, e: RecordEnvelope) {
        val old = rawQuery("SELECT $columns FROM snapshots WHERE $where AND record_id=?", scope.args + e.id)
            .use { if (it.moveToFirst()) it.record() else null }
        if (old != null) {
            require(old.kind == e.kind)
            if (old.version > e.version) return
            if (old.version == e.version) { check(old == e); return }
            check(!old.deleted)
        }
        check(insertWithOnConflict("snapshots", null, values(scope, e), SQLiteDatabase.CONFLICT_REPLACE) > 0)
    }

    private fun values(scope: SharedTaskScope, e: RecordEnvelope) = scope.content().apply {
        put("op_id", e.op); put("record_id", e.id); put("kind", e.kind.wire); put("actor_id", e.actor)
        put("version", e.version); put("deleted", if (e.deleted) 1 else 0)
        put("ciphertext", e.ciphertext); put("sequence", e.sequence)
    }

    private fun Cursor.record() = RecordEnvelope(getString(0), getString(1), FamilyRecordKind.read(getString(2)),
        getString(3), getLong(4), getInt(5) != 0, getString(6), getLong(7))

    companion object {
        private var instance: FamilyRecordStore? = null
        @Synchronized fun get(context: Context): FamilyRecordStore = instance ?: FamilyRecordStore(context).also { instance = it }
    }
}
