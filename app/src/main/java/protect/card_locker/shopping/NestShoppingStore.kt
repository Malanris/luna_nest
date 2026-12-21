package protect.card_locker.shopping

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

internal data class ShoppingList(val id: Long, val name: String)
internal data class ShoppingEntry(
    val id: Long, val listId: Long, val name: String,
    val quantity: String, val category: String, val bought: Boolean,
    val purchaseSource: String? = null
)
internal data class ShoppingSnapshot(
    val lists: List<ShoppingList> = emptyList(),
    val entries: List<ShoppingEntry> = emptyList()
)

internal class NestShoppingDb(context: Context, name: String = "nest-shopping.db") :
    SQLiteOpenHelper(context.applicationContext, name, null, 2) {

    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE lists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL)")
        db.execSQL(
            "CREATE TABLE items (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, list_id INTEGER NOT NULL REFERENCES lists(id) ON DELETE CASCADE," +
                "name TEXT NOT NULL, quantity TEXT NOT NULL, category TEXT NOT NULL, bought INTEGER NOT NULL DEFAULT 0, purchase_cycle TEXT)"
        )
        db.execSQL("CREATE INDEX items_by_list ON items(list_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        require(oldVersion == 1 && newVersion == 2)
        db.execSQL("ALTER TABLE items ADD COLUMN purchase_cycle TEXT")
    }

    fun snapshot(): ShoppingSnapshot {
        val db = readableDatabase
        val lists = db.rawQuery("SELECT id, name FROM lists ORDER BY id", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(ShoppingList(cursor.getLong(0), cursor.getString(1))) }
        }
        val entries = db.rawQuery(
            "SELECT id, list_id, name, quantity, category, bought, purchase_cycle FROM items ORDER BY id", null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(ShoppingEntry(
                    cursor.getLong(0), cursor.getLong(1), cursor.getString(2),
                    cursor.getString(3), cursor.getString(4), cursor.getInt(5) != 0,
                    if (cursor.getInt(5) != 0) "local:${cursor.getLong(0)}:${cursor.getString(6) ?: "legacy"}" else null
                ))
            }
        }
        return ShoppingSnapshot(lists, entries)
    }

    fun createList(name: String): Long = writableDatabase.insertOrThrow(
        "lists", null, ContentValues().apply { put("name", requireName(name)) }
    )

    fun renameList(id: Long, name: String) {
        writableDatabase.update("lists", ContentValues().apply { put("name", requireName(name)) },
            "id = ?", arrayOf(id.toString()))
    }

    fun addItem(listId: Long, name: String, quantity: String, category: String): Long =
        writableDatabase.insertOrThrow("items", null, itemValues(name, quantity, category).apply {
            put("list_id", listId)
        })

    fun addToDefaultList(defaultName: String, name: String, quantity: String): Long =
        writableDatabase.transaction {
            val listId = rawQuery("SELECT id FROM lists ORDER BY id LIMIT 1", null).use {
                if (it.moveToFirst()) it.getLong(0) else null
            } ?: createList(defaultName)
            addItem(listId, name, quantity, "")
            listId
        }

    fun editItem(item: ShoppingEntry, name: String, quantity: String, category: String) {
        writableDatabase.update("items", itemValues(name, quantity, category),
            "id = ? AND list_id = ?", itemArgs(item))
    }

    fun setBought(item: ShoppingEntry, bought: Boolean) {
        writableDatabase.update("items", ContentValues().apply {
            put("bought", if (bought) 1 else 0)
            if (bought) put("purchase_cycle", UUID.randomUUID().toString()) else putNull("purchase_cycle")
        }, "id = ? AND list_id = ? AND bought <> ?", itemArgs(item) + if (bought) "1" else "0")
    }

    fun deleteItem(item: ShoppingEntry) {
        writableDatabase.delete("items", "id = ? AND list_id = ?", itemArgs(item))
    }

    fun clearBought(listId: Long) {
        writableDatabase.delete("items", "list_id = ? AND bought = 1", arrayOf(listId.toString()))
    }

    fun deleteList(id: Long) {
        writableDatabase.delete("lists", "id = ?", arrayOf(id.toString()))
    }

    private fun itemArgs(item: ShoppingEntry) = arrayOf(item.id.toString(), item.listId.toString())

    private fun itemValues(name: String, quantity: String, category: String) = ContentValues().apply {
        put("name", requireName(name))
        put("quantity", quantity.trim())
        put("category", category.trim())
    }

    private fun requireName(value: String): String = value.trim().also { require(it.isNotEmpty()) }

    companion object {
        @Volatile private var instance: NestShoppingDb? = null
        fun get(context: Context): NestShoppingDb =
            instance ?: synchronized(this) {
                instance ?: NestShoppingDb(context.applicationContext).also { instance = it }
            }
    }
}

internal data class NestShoppingState(
    val data: ShoppingSnapshot = ShoppingSnapshot(),
    val selectedId: Long? = null,
    val loading: Boolean = true,
    val error: Boolean = false
) {
    val selected get() = data.lists.firstOrNull { it.id == selectedId }
    val selectedEntries get() = data.entries.filter { it.listId == selectedId }
    val pendingCount get() = data.entries.count { !it.bought }
}

internal interface NestShoppingActions {
    fun refresh()
    fun select(id: Long)
    fun addList(name: String)
    fun rename(id: Long, name: String)
    fun removeList(id: Long)
    fun addQuick(listId: Long?, defaultName: String, name: String, quantity: String, onFinished: (Boolean) -> Unit)
    fun edit(item: ShoppingEntry, name: String, quantity: String, category: String)
    fun mark(item: ShoppingEntry, bought: Boolean)
    fun remove(item: ShoppingEntry)
    fun removeBought(listId: Long)
}

internal class NestShoppingModel(application: Application, private val savedState: SavedStateHandle) :
    AndroidViewModel(application), NestShoppingActions {
    private val db = NestShoppingDb.get(application)
    private val serial = Mutex()
    private val mutableState = MutableStateFlow(NestShoppingState(selectedId = savedState[SELECTED_LIST]))
    val state = mutableState.asStateFlow()

    init { refresh() }

    override fun refresh() = mutate { null }

    override fun select(id: Long) {
        mutableState.update { state ->
            if (state.data.lists.any { it.id == id }) state.copy(selectedId = id) else state
        }
        savedState[SELECTED_LIST] = mutableState.value.selectedId
    }

    override fun addList(name: String) = mutate { createList(name) }
    override fun rename(id: Long, name: String) = mutate { renameList(id, name); null }
    override fun removeList(id: Long) = mutate { deleteList(id); null }
    override fun addQuick(listId: Long?, defaultName: String, name: String, quantity: String, onFinished: (Boolean) -> Unit) =
        mutate(onFinished) {
            if (listId == null) addToDefaultList(defaultName, name, quantity)
            else { addItem(listId, name, quantity, ""); null }
        }
    override fun edit(item: ShoppingEntry, name: String, quantity: String, category: String) =
        mutate { editItem(item, name, quantity, category); null }
    override fun mark(item: ShoppingEntry, bought: Boolean) = mutate { setBought(item, bought); null }
    override fun remove(item: ShoppingEntry) = mutate { deleteItem(item); null }
    override fun removeBought(listId: Long) = mutate { clearBought(listId); null }

    private fun mutate(action: NestShoppingDb.() -> Long?) = mutate({}, action)

    private fun mutate(onFinished: (Boolean) -> Unit, action: NestShoppingDb.() -> Long?) {
        viewModelScope.launch {
            serial.withLock {
                try {
                    val (nextId, snapshot) = withContext(Dispatchers.IO) { db.action() to db.snapshot() }
                    mutableState.update { before ->
                        val candidate = nextId ?: before.selectedId
                        NestShoppingState(
                            data = snapshot,
                            selectedId = candidate?.takeIf { id -> snapshot.lists.any { it.id == id } }
                                ?: snapshot.lists.firstOrNull()?.id,
                            loading = false
                        )
                    }
                    savedState[SELECTED_LIST] = mutableState.value.selectedId
                    onFinished(true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: android.database.SQLException) {
                    mutableState.update { it.copy(loading = false, error = true) }
                    onFinished(false)
                }
            }
        }
    }

    private companion object {
        const val SELECTED_LIST = "shopping_selected_list"
    }
}
