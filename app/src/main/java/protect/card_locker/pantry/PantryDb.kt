package protect.card_locker.pantry

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal class PantryDb(context: Context, name: String = "nest-pantry.db") :
    SQLiteOpenHelper(context.applicationContext, name, null, 2) {
    private val changes = MutableStateFlow(0)
    val revision = changes.asStateFlow()

    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE pantry_items (id TEXT PRIMARY KEY NOT NULL,name TEXT NOT NULL,unit TEXT NOT NULL,minimum TEXT NOT NULL DEFAULT '0')")
        db.execSQL("CREATE TABLE pantry_movements (id TEXT PRIMARY KEY NOT NULL," +
            "parent TEXT NOT NULL REFERENCES pantry_items(id), delta TEXT NOT NULL, purchase TEXT UNIQUE)")
        db.execSQL("CREATE INDEX pantry_movements_by_parent ON pantry_movements(parent)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        require(oldVersion == 1 && newVersion == 2)
        db.execSQL("ALTER TABLE pantry_items ADD COLUMN minimum TEXT NOT NULL DEFAULT '0'")
    }

    fun snapshot(): PantrySnapshot = readableDatabase.transaction {
        val items = rawQuery("SELECT id,name,unit,minimum FROM pantry_items", null).use { c ->
            buildList { while (c.moveToNext()) add(PantryItem(c.getString(0), c.getString(1), c.getString(2), pantryMinimum(c.getString(3)) ?: java.math.BigDecimal.ZERO)) }
        }
        val moves = rawQuery("SELECT id,parent,delta,purchase FROM pantry_movements", null).use { c ->
            buildList {
                while (c.moveToNext()) add(PantryMovement(c.getString(0), c.getString(1),
                    c.getString(2).toBigDecimal(), c.getString(3)))
            }
        }
        PantrySnapshot(items, moves)
    }

    /** Item and its initial movement commit together; a duplicate purchase aborts both additions. */
    fun save(item: PantryItem?, movement: PantryMovement?) {
        writableDatabase.transaction {
            item?.let {
                insertOrThrow("pantry_items", null, ContentValues().apply {
                    put("id", it.id); put("name", it.name); put("unit", it.unit)
                    put("minimum", requireNotNull(pantryMinimum(it.minimum.pantryText())).pantryText())
                })
            }
            movement?.let {
                insertOrThrow("pantry_movements", null, ContentValues().apply {
                    put("id", it.id); put("parent", it.parent); put("delta", it.delta.pantryText()); put("purchase", it.purchase)
                })
            }
        }
        changes.update { it + 1 }
    }

    fun setMinimum(id: String, minimum: java.math.BigDecimal) {
        val checked = requireNotNull(pantryMinimum(minimum.pantryText()))
        val changed = writableDatabase.update("pantry_items", ContentValues().apply {
            put("minimum", checked.pantryText())
        }, "id = ?", arrayOf(id))
        if (changed != 1) throw android.database.SQLException("Pantry item not found")
        changes.update { it + 1 }
    }

    companion object {
        @Volatile private var instance: PantryDb? = null
        fun get(context: Context): PantryDb = instance ?: synchronized(this) {
            instance ?: PantryDb(context).also { instance = it }
        }
    }
}
