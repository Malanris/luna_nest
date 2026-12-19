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
