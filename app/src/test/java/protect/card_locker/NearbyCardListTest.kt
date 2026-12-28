package protect.card_locker

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.zxing.BarcodeFormat
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import protect.card_locker.DBHelper.LoyaltyCardArchiveFilter.Unarchived
import protect.card_locker.DBHelper.LoyaltyCardOrder.Alpha
import protect.card_locker.DBHelper.LoyaltyCardOrderDirection.Ascending
import protect.card_locker.nearby.*
import protect.card_locker.familyrecords.cards.FamilyCardUsage
import protect.card_locker.familytasks.SharedTaskScope
import java.math.BigDecimal

@RunWith(RobolectricTestRunner::class)
class NearbyCardListTest {
    @Test fun localDistanceOrderAndFilterComposeWithSearchAndGroup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        TestHelpers.getEmptyDb(context).use { helper ->
            val db = helper.writableDatabase
            fun card(name: String): Int = DBHelper.insertLoyaltyCard(db, context, name, "", null, null,
                BigDecimal.ZERO, null, "123456", null, CatimaBarcode.fromBarcode(BarcodeFormat.CODE_128),
                Charsets.UTF_8, null, 0, 0, 0).toInt()
            val unknown = card("Alpha")
            val near = card("Market nearest")
            val far = card("Market farther")
            DBHelper.insertGroup(db, context, "Family")
            val group = DBHelper.getGroup(db, "Family")
            DBHelper.setLoyaltyCardGroups(db, context, near, listOf(group))
            DBHelper.setLoyaltyCardGroups(db, context, unknown, listOf(group))
            fun ids(search: String = "", filtered: List<Int>? = null, ranked: List<Int> = listOf(near, far),
                selected: Group? = null): List<Int> = DBHelper.getNearbyLoyaltyCardCursor(db, search, selected,
                Alpha, Ascending, Unarchived, filtered, ranked).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getInt(cursor.getColumnIndexOrThrow(DBHelper.LoyaltyCardDbIds.ID))) }
            }
            assertEquals(listOf(near, far, unknown), ids())
            assertEquals(listOf(near, far), ids(search = "Market"))
            assertEquals(listOf(near, unknown), ids(selected = group))
            assertEquals(listOf(near), ids(filtered = listOf(near, far), selected = group))
            assertEquals(emptyList<Int>(), ids(filtered = emptyList()))
            assertEquals(listOf(unknown, far, near), ids(ranked = emptyList()))
            assertEquals(3, DBHelper.getLoyaltyCardCount(db))
        }
    }

    @Test fun familySortRetainsOrdinaryOrderForUnknownAndIsScoped() {
        val normal = listOf("alpha", "bravo", "charlie", "delta")
        assertEquals(listOf("charlie", "bravo", "alpha", "delta"), sortByStoreDistance(normal,
            mapOf("charlie" to 110.0, "bravo" to 800.0, "delta" to Double.NaN)) { it })
        assertEquals(normal, sortByStoreDistance(normal, emptyMap()) { it })
        assertEquals(100, cardStoreDistanceMeters(18.0))
        assertEquals(400, cardStoreDistanceMeters(410.0))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = SharedTaskScope("https://example.test", "a", "family")
        val usage = FamilyCardUsage(context, scope)
        usage.setDistanceOrder()
        assertTrue(FamilyCardUsage(context, scope).isDistanceOrder())
        assertFalse(FamilyCardUsage(context, scope.copy(familyId = "other")).isDistanceOrder())
        usage.setOrder(Alpha, Ascending)
        assertFalse(usage.isDistanceOrder())
    }

    @Test fun locationRefreshOnlyChangesSqlWhenMembershipOrRankChanges() {
        val first = CardsNearbyState(status = NearbyStatus.READY,
            distances = mapOf("1" to 100.0, "2" to 550.0), nearbyIds = setOf("1"))
        val moved = first.copy(distances = mapOf("1" to 130.0, "2" to 600.0))
        val crossed = moved.copy(distances = mapOf("1" to 610.0, "2" to 120.0), nearbyIds = setOf("2"))
        assertEquals(nearbyQueryKey(first, false, false), nearbyQueryKey(crossed, false, false))
        assertEquals(nearbyQueryKey(first, true, true), nearbyQueryKey(moved, true, true))
        assertEquals(nearbyQueryKey(first, false, true), nearbyQueryKey(moved, false, true))
        assertNotEquals(nearbyQueryKey(first, true, false), nearbyQueryKey(crossed, true, false))
        assertNotEquals(nearbyQueryKey(first, false, true), nearbyQueryKey(crossed, false, true))
        assertEquals(nearbyQueryKey(first, false, false), nearbyQueryKey(CardsNearbyState(), false, false))
    }

    @Test fun labelForUnmatchedCardsOnlyAfterSuccessfulSearch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ready = CardsNearbyState(enabled = true, permission = true, status = NearbyStatus.READY,
            distances = mapOf("near" to 410.0), searchedIds = setOf("near", "far"))
        assertEquals(context.getString(R.string.nearby_distance_compact, 400), cardStoreDistanceLabel(context, ready, "near"))
        assertEquals(context.getString(R.string.nearby_distance_outside_radius), cardStoreDistanceLabel(context, ready, "far"))
        assertNull(cardStoreDistanceLabel(context, ready, "not-searched"))
        for (status in NearbyStatus.entries.filter { it != NearbyStatus.READY }) {
            assertNull(cardStoreDistanceLabel(context, ready.copy(status = status), "far"))
            assertNull(cardStoreDistanceLabel(context, ready.copy(status = status), "near"))
        }
        assertEquals(listOf("near", "far"), sortByStoreDistance(listOf("far", "near"), ready.distances) { it })
    }

    @Test fun displayPreferenceIsPersistentAndIndependentOfFilteringAndSorting() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences(NEARBY_PREFS, Context.MODE_PRIVATE)
        prefs.edit().remove(SHOW_CARD_DISTANCE).commit()
        assertTrue(CardDistanceDisplay.isShown(ctx))
        val searching = CardsNearbyState(enabled = true, permission = true, status = NearbyStatus.SEARCHING)
        val ready = searching.copy(status = NearbyStatus.READY,
            distances = mapOf("1" to 205.0), nearbyIds = setOf("1"), searchedIds = setOf("1", "2"))
        val rank = nearbyQueryKey(ready, true, true)
        assertTrue(CardDistanceDisplay.reserveLine(searching, true))
        assertTrue(CardDistanceDisplay.reserveLine(ready, true))
        CardDistanceDisplay.setShown(ctx, false)
        assertFalse(CardDistanceDisplay.isShown(ctx.createConfigurationContext(ctx.resources.configuration)))
        assertFalse(CardDistanceDisplay.reserveLine(searching, false))
        assertFalse(CardDistanceDisplay.reserveLine(ready, false))
        assertEquals(rank, nearbyQueryKey(ready, true, true))
        assertFalse(CardDistanceDisplay.reserveLine(ready.copy(permission = false), true))
        assertFalse(CardDistanceDisplay.reserveLine(ready.copy(enabled = false), true))
        CardDistanceDisplay.setShown(ctx, true)
        assertTrue(CardDistanceDisplay.isShown(ctx))
    }

    @Test fun reservedDistanceLineDoesNotChangeCardHeightOnResultsOrRefresh() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val configuration = android.content.res.Configuration(ctx.resources.configuration).apply { fontScale = 1.6f }
        val theme = android.view.ContextThemeWrapper(ctx.createConfigurationContext(configuration), R.style.AppTheme)
        val binding = protect.card_locker.databinding.LoyaltyCardLayoutBinding.inflate(android.view.LayoutInflater.from(theme))
        binding.store.visibility = android.view.View.VISIBLE
        binding.store.text = "Магнит"
        binding.star.visibility = android.view.View.GONE
        binding.archivedIcon.visibility = android.view.View.GONE
        fun height(): Int {
            binding.root.measure(android.view.View.MeasureSpec.makeMeasureSpec(300, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
            binding.root.layout(0, 0, binding.root.measuredWidth, binding.root.measuredHeight)
            return binding.root.measuredHeight
        }
        CardDistanceDisplay.bind(binding.nearbyDistance, null, true)
        assertEquals(android.view.View.INVISIBLE, binding.nearbyDistance.visibility)
        val reserved = height()
        CardDistanceDisplay.bind(binding.nearbyDistance, "≈ 1300 м", true)
        assertEquals(android.view.View.VISIBLE, binding.nearbyDistance.visibility)
        assertEquals("≈ 1300 м", binding.nearbyDistance.text.toString())
        assertEquals(reserved, height())
        CardDistanceDisplay.bind(binding.nearbyDistance, "> 2 км", true)
        assertEquals(reserved, height())
        CardDistanceDisplay.bind(binding.nearbyDistance, null, true)
        assertEquals(reserved, height())
        CardDistanceDisplay.bind(binding.nearbyDistance, "≈ 1300 м", false)
        assertEquals(android.view.View.GONE, binding.nearbyDistance.visibility)
        assertEquals("", binding.nearbyDistance.text.toString())
        assertTrue(height() < reserved)
    }

    @Test fun nearestFilterIsNarrowerThanDistanceSortAndMissingCardsRemainUnknown() {
        val fix = GeoFix(GeoPoint(55.0, 83.0), 15f)
        val cards = listOf(NearbyCard("nearest", "My store", "Пятёрочка"), NearbyCard("farther", "Магнит"), NearbyCard("unknown", "Лента"))
        val stores = listOf(NearbyPlace(GeoPoint(55.002, 83.0), listOf("Пятёрочка")),
            NearbyPlace(GeoPoint(55.004, 83.0), listOf("Пятёрочка")),
            NearbyPlace(GeoPoint(55.012, 83.0), listOf("Магнит")),
            NearbyPlace(GeoPoint(55.05, 83.0), listOf("Лента")))
        val distances = distancesToNearbyStores(cards, fix, stores)
        assertEquals(setOf("nearest", "farther"), distances.keys)
        assertEquals(listOf("nearest"), matchNearbyCards(cards, fix, stores).map { it.card.id })
        assertTrue(distances.getValue("nearest") < distances.getValue("farther"))
        assertTrue(distancesToNearbyStores(cards, null, stores).isEmpty())
    }
}
