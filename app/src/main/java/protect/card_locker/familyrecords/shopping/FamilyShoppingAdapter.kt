package protect.card_locker.familyrecords.shopping

import android.graphics.Rect
import java.util.UUID
import protect.card_locker.pantry.PantryConnection
import protect.card_locker.pantry.pantrySnapshot
import protect.card_locker.pantry.pantryMinimumWrite
import protect.card_locker.pantry.toPantryWrite
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import org.json.JSONObject
import protect.card_locker.familyrecords.FamilyRecord
import protect.card_locker.familyrecords.FamilyRecordKind
import protect.card_locker.familyrecords.FamilyRecordWrite
import protect.card_locker.familyrecords.familyUiIds
import protect.card_locker.shopping.NestShoppingActions
import protect.card_locker.shopping.NestShoppingScreen
import protect.card_locker.shopping.NestShoppingState
import protect.card_locker.shopping.ShoppingEntry
import protect.card_locker.shopping.ShoppingList
import protect.card_locker.shopping.ShoppingSnapshot

@Composable
internal fun FamilyShoppingAdapter(records: List<FamilyRecord>, canWrite: Boolean, active: Boolean, hinge: Rect?, pantryAvailable: Boolean,
    pantryNeedsUpgrade: Boolean,
    submit: (List<FamilyRecordWrite>, (Boolean) -> Unit) -> Unit) {
    val listKind = FamilyRecordKind.SHOPPING_LIST
    val itemKind = FamilyRecordKind.SHOPPING_ITEM
    val shopping = remember(records) { records.filter { it.kind == listKind || it.kind == itemKind } }
    val ids = remember(shopping) { familyUiIds(shopping.map { it.id }) }
    val byUi = remember(shopping, ids) { shopping.associateBy { ids.getValue(it.id) } }
    val snapshot = remember(shopping, ids) {
        val listRows = shopping.filter { it.kind == listKind }
        val remoteLists = listRows.map { it.id }.toSet()
        ShoppingSnapshot(
            listRows.map { ShoppingList(ids.getValue(it.id), it.payload.optString("name")) }.sortedBy { it.name },
            shopping.filter { it.kind == itemKind }.mapNotNull { row ->
                val parent = row.payload.optString("list")
                if (parent !in remoteLists) null else ShoppingEntry(ids.getValue(row.id), ids.getValue(parent),
                    row.payload.optString("name"), row.payload.optString("quantity"),
                    row.payload.optString("category"), row.payload.optBoolean("bought"),
                    if (row.payload.optBoolean("bought")) "family:${row.id}:${row.payload.optString("purchase_cycle", "legacy")}" else null)
            }
        )
    }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val listId = selected?.let(ids::get)?.takeIf { candidate -> snapshot.lists.any { it.id == candidate } }
        ?: snapshot.lists.firstOrNull()?.id
    fun write(items: List<FamilyRecordWrite>, done: (Boolean) -> Unit = {}) {
        if (!canWrite || busy || items.isEmpty() || items.size > 500) {
            if (items.size > 500) failed = true
            done(false)
            return
        }
        failed = false
        busy = true
        submit(items) { ok -> busy = false; failed = !ok; done(ok) }
    }
    fun delete(row: FamilyRecord) =
        FamilyRecordWrite(row.kind, JSONObject(), row.id, row.version, deleted = true)
    fun update(item: ShoppingEntry, product: Product) {
        val row = byUi[item.id]?.takeIf { it.kind == itemKind && !it.pending } ?: return
        val parent = byUi[item.listId]?.takeIf { it.kind == listKind && !it.pending } ?: return
        val cycle = if (!product.bought) null
            else if (!row.payload.optBoolean("bought")) UUID.randomUUID().toString()
            else row.payload.optString("purchase_cycle").takeIf { it.isNotBlank() }
        write(listOf(FamilyRecordWrite(itemKind,
            product.copy(name = product.name.take(160), qty = product.qty.take(40),
                category = product.category.take(80), purchaseCycle = cycle).json(parent.id),
            row.id, row.version)))
    }
    val actions = object : NestShoppingActions {
        override fun refresh() { failed = false }
        override fun select(id: Long) { selected = byUi[id]?.takeIf { it.kind == listKind }?.id }
        override fun addList(name: String) {
            val row = FamilyRecordWrite(listKind, JSONObject().put("name", name.trim().take(120)))
            write(listOf(row)) { if (it) selected = row.id }
        }
        override fun rename(id: Long, name: String) {
            val row = byUi[id]?.takeIf { it.kind == listKind && !it.pending } ?: return
            write(listOf(FamilyRecordWrite(listKind, JSONObject().put("name", name.trim().take(120)), row.id, row.version)))
        }
        override fun removeList(id: Long) {
            val row = byUi[id]?.takeIf { it.kind == listKind && !it.pending } ?: return
            write(listOf(delete(row)))
        }
        override fun addQuick(listId: Long?, defaultName: String, name: String, quantity: String, onFinished: (Boolean) -> Unit) {
            val product = Product(name.take(160), quantity.take(40))
            if (listId == null) {
                val row = FamilyRecordWrite(listKind, JSONObject().put("name", defaultName))
                write(listOf(row, FamilyRecordWrite(itemKind, product.json(row.id)))) {
                    if (it) selected = row.id
                    onFinished(it)
                }
            } else {
                val row = byUi[listId]?.takeIf { it.kind == listKind && !it.pending } ?: return onFinished(false)
                write(listOf(FamilyRecordWrite(itemKind, product.json(row.id))), onFinished)
            }
        }
        override fun edit(item: ShoppingEntry, name: String, quantity: String, category: String) =
            update(item, Product(name, quantity, category, item.bought))
        override fun mark(item: ShoppingEntry, bought: Boolean) =
            update(item, Product(item.name, item.quantity, item.category, bought))
        override fun remove(item: ShoppingEntry) {
            val row = byUi[item.id]?.takeIf { it.kind == itemKind && !it.pending } ?: return
            write(listOf(delete(row)))
        }
        override fun removeBought(listId: Long) {
            val eligible = snapshot.entries.filter { it.listId == listId && it.bought }
            val rows = eligible.mapNotNull { byUi[it.id]?.takeIf { row -> !row.pending } }
            if (rows.size != eligible.size) { failed = true; return }
            write(rows.map(::delete))
        }
    }
    val pantry = remember(records) { pantrySnapshot(records) }
    NestShoppingScreen(NestShoppingState(snapshot, listId, loading = false, error = failed),
        actions, active, hinge, canEdit = canWrite,
        familyPantry = PantryConnection(pantry, available = pantryAvailable, loading = false,
            needsUpgrade = pantryNeedsUpgrade, setMinimum = { item, minimum, done ->
                val change = pantryMinimumWrite(records, item.id, minimum)
                if (change == null) done(false) else write(listOf(change), done)
            }) { item, movement, done ->
            write(listOfNotNull(item?.toPantryWrite(), movement?.toPantryWrite()), done)
        })
}
