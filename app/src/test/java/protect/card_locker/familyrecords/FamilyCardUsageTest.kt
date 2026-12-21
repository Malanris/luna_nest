package protect.card_locker.familyrecords

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import protect.card_locker.DBHelper.LoyaltyCardOrder.*
import protect.card_locker.DBHelper.LoyaltyCardOrderDirection.*
import protect.card_locker.familyrecords.cards.FamilyCardUsage
import protect.card_locker.familyrecords.cards.orderFamilyCards
import protect.card_locker.familytasks.SharedTaskScope

@RunWith(RobolectricTestRunner::class)
class FamilyCardUsageTest {
    @Test fun frequencyAndRecencyAreDistinctAndHistoryIsScoped() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = SharedTaskScope("https://nest.example.test", "alice", "family")
        val usage = FamilyCardUsage(ctx, scope)
        val cards = listOf("Charlie", "Alpha", "Bravo").map {
            FamilyRecord(it, FamilyRecordKind.CARD, JSONObject().put("name", it), 1, false)
        }
        usage.record("Charlie", 10L)
        usage.record("Charlie", 20L)
        usage.record("Bravo", 30L)
        assertEquals(listOf("Alpha", "Bravo", "Charlie"), orderFamilyCards(cards, Alpha, Ascending, usage::stats).map { it.id })
        assertEquals(listOf("Charlie", "Bravo", "Alpha"), orderFamilyCards(cards, MostUsed, Ascending, usage::stats).map { it.id })
        assertEquals(listOf("Bravo", "Charlie", "Alpha"), orderFamilyCards(cards, LastUsed, Ascending, usage::stats).map { it.id })
        assertEquals(listOf("Bravo", "Charlie", "Alpha"), orderFamilyCards(cards, MostUsed, Descending, usage::stats).map { it.id })
        usage.setOrder(MostUsed, Descending)
        assertEquals(MostUsed, FamilyCardUsage(ctx, scope).getOrder())
        assertEquals(Descending, FamilyCardUsage(ctx, scope).getDirection())
        assertNull(FamilyCardUsage(ctx, scope.copy(accountId = "bob")).stats("Charlie"))
        assertNull(FamilyCardUsage(ctx, scope.copy(familyId = "other")).stats("Charlie"))
        assertNull(FamilyCardUsage(ctx, scope.copy(server = "https://other.example.test")).stats("Charlie"))
        assertFalse(cards.first().payload.has("count"))
    }
}
