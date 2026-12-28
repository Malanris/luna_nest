package protect.card_locker.shopping

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NestShoppingStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun progressReflectsOnlySelectedListAndRestoringUpdatesCount() {
        val file = "shopping-progress-test.db"
        context.deleteDatabase(file)
        NestShoppingDb(context, file).use { store ->
            assertEquals(0f, shoppingProgress(emptyList()), 0f)
            val a = store.createList("A")
            val b = store.createList("B")
            val milk = store.addItem(a, "Milk", "1 l", "Dairy")
            store.addItem(a, "Bread", "1", "Bakery")
            store.addItem(b, "Apples", "2 kg", "Produce")
            val item = store.snapshot().entries.first { it.id == milk }
            store.setBought(item, true)
            assertEquals(.5f, shoppingProgress(NestShoppingState(store.snapshot(), a).selectedEntries), 0f)
            assertEquals(0f, shoppingProgress(NestShoppingState(store.snapshot(), b).selectedEntries), 0f)
            store.setBought(item, false)
            assertEquals(0f, shoppingProgress(NestShoppingState(store.snapshot(), a).selectedEntries), 0f)
        }
    }

    @Test
    fun multipleListsQuantitiesAndPurchasedStatusSurviveReopen() {
        val file = "shopping-reopen-test.db"
        context.deleteDatabase(file)
        val store = NestShoppingDb(context, file)
        val first = store.createList("Groceries")
        val second = store.createList("Home")
        val milk = store.addItem(first, "Milk", "2 l", "Dairy")
        val soap = store.addItem(second, "Soap", "", "Household")
        store.setBought(store.snapshot().entries.first { it.id == milk }, true)
        store.renameList(second, "Essentials")
        store.close()

        NestShoppingDb(context, file).use { reopened ->
            val snapshot = reopened.snapshot()
            assertEquals(listOf("Groceries", "Essentials"), snapshot.lists.map { it.name })
            val entry = snapshot.entries.first { it.id == milk }
            assertEquals("2 l", entry.quantity)
            assertEquals("Dairy", entry.category)
            assertTrue(entry.bought)
            assertEquals(second, snapshot.entries.first { it.id == soap }.listId)
            val state = NestShoppingState(snapshot, first, loading = false)
            assertEquals(1, state.pendingCount)
            assertEquals(listOf(milk), state.selectedEntries.map { it.id })
            reopened.editItem(entry, "Whole milk", "3 l", "Groceries")
            val edited = reopened.snapshot().entries.first { it.id == milk }
            assertEquals("Whole milk", edited.name)
            assertEquals("3 l", edited.quantity)
            assertEquals("Groceries", edited.category)
            assertTrue(edited.bought)

        }
    }

    @Test
    fun firstQuickEntryCreatesOneListAndBoughtItemCanBeReused() {
        val file = "shopping-reuse-test.db"
        context.deleteDatabase(file)
        val store = NestShoppingDb(context, file)
        val list = store.addToDefaultList("Groceries", "  Milk  ", "  2 l ")
        val milk = store.snapshot().entries.single()
        assertEquals(list, milk.listId)
        assertEquals("Milk", milk.name)
        assertEquals("2 l", milk.quantity)
        store.setBought(milk, true)
        val sameList = store.addToDefaultList("Other", "Eggs", "6")
        assertEquals(list, sameList)
        assertEquals(listOf("Groceries"), store.snapshot().lists.map { it.name })
        store.close()

        NestShoppingDb(context, file).use { reopened ->
            val purchased = reopened.snapshot().entries.first { it.id == milk.id }
            assertTrue(purchased.bought)
            reopened.setBought(purchased, false)
            assertEquals(milk, reopened.snapshot().entries.first { it.id == milk.id })
            assertEquals(2, reopened.snapshot().entries.size)
        }
    }

    @Test
    fun v1PurchasedItemsSurviveAndEachNewPurchaseGetsExactlyOneCycle() {
        val file = "shopping-purchase-cycle-migration.db"
        context.deleteDatabase(file)
        context.openOrCreateDatabase(file, Context.MODE_PRIVATE, null).use { old ->
            old.execSQL("CREATE TABLE lists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL)")
            old.execSQL("CREATE TABLE items (id INTEGER PRIMARY KEY AUTOINCREMENT, list_id INTEGER NOT NULL REFERENCES lists(id) ON DELETE CASCADE,name TEXT NOT NULL,quantity TEXT NOT NULL,category TEXT NOT NULL,bought INTEGER NOT NULL DEFAULT 0)")
            old.execSQL("INSERT INTO lists VALUES (1,'List')")
            old.execSQL("INSERT INTO items VALUES (7,1,'Milk','2 l','Dairy',1)")
            old.version = 1
        }
        NestShoppingDb(context, file).use { store ->
            val old = store.snapshot().entries.single()
            assertEquals("2 l", old.quantity)
            assertEquals("Dairy", old.category)
            assertEquals("local:7:legacy", old.purchaseSource)
            store.setBought(old, false)
            assertNull(store.snapshot().entries.single().purchaseSource)
            store.setBought(old, true)
            val cycle = store.snapshot().entries.single().purchaseSource
            assertNotNull(cycle)
            assertNotEquals(old.purchaseSource, cycle)
            store.setBought(old, true)
            assertEquals(cycle, store.snapshot().entries.single().purchaseSource)
        }
    }

    @Test
    fun failedFirstQuickEntryDoesNotLeaveAnEmptyList() {
        val file = "shopping-first-entry-failure-test.db"
        context.deleteDatabase(file)
        NestShoppingDb(context, file).use { store ->
            assertThrows(IllegalArgumentException::class.java) {
                store.addToDefaultList("Groceries", "   ", "")
            }
            assertTrue(store.snapshot().lists.isEmpty())
        }
    }

    @Test
    fun clearingAndDeletingOneListDoNotTouchTheOther() {
        val file = "shopping-delete-test.db"
        context.deleteDatabase(file)
        NestShoppingDb(context, file).use { store ->
            val first = store.createList("A")
            val second = store.createList("B")
            val keepFirst = store.addItem(first, "Apples", "", "")
            val checked = store.addItem(first, "Bread", "", "")
            val keepSecond = store.addItem(second, "Tea", "", "")
            var snapshot = store.snapshot()
            store.setBought(snapshot.entries.first { it.id == checked }, true)
            store.setBought(snapshot.entries.first { it.id == keepSecond }, true)
            store.clearBought(first)
            assertEquals(listOf(keepFirst, keepSecond), store.snapshot().entries.map { it.id })
            store.deleteList(first)
            snapshot = store.snapshot()
            assertEquals(listOf(second), snapshot.lists.map { it.id })
            assertEquals(listOf(keepSecond), snapshot.entries.map { it.id })
        }
    }
}
