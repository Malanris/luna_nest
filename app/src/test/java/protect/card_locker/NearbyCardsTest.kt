package protect.card_locker

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import protect.card_locker.nearby.*

@RunWith(RobolectricTestRunner::class)
class NearbyCardsTest {
    private val point = GeoPoint(55.0371, 82.9184)
    private val precise = GeoFix(point, 25f)
    private fun place(lat: Double, name: String, vararg names: String) =
        NearbyPlace(GeoPoint(lat, point.longitude), listOf(name) + names)

    @Test fun nearestBranchIsSelectedAndAllBranchesWork() {
        val cards = listOf(NearbyCard("1", "Моя карта", "Пятёрочка"), NearbyCard("2", "Магнит"))
        val first = place(point.latitude + 0.001, "Пятёрочка")
        val second = place(point.latitude + 0.003, "Pyaterochka")
        val matches = matchNearbyCards(cards, precise, listOf(second, first, place(point.latitude + 0.004, "Магнит")))
        assertEquals(listOf("1", "2"), matches.map { it.card.id })
        assertEquals(distanceMeters(point, first.point), matches[0].distanceMeters, 0.001)
        assertEquals("1", matchNearbyCards(cards, precise, listOf(second)).single().card.id)
    }

    @Test fun similarNamesAreNotFuzzyMatchedAndUnknownNamesAreExact() {
        assertNull(networkKey("Магазин"))
        assertNotEquals(networkKey("Магнит"), networkKey("Магнит Косметик"))
        assertEquals(networkKey("Карта Пятёрочка"), networkKey("pyaterochka"))
        val cards = listOf(NearbyCard("1", "Магнит"), NearbyCard("2", "Мой любимый магазин", "Семейный маркет"))
        assertEquals("2", matchNearbyCards(cards, precise, listOf(place(point.latitude, "Магнит Косметик"),
            place(point.latitude, "Семейный маркет"))).single().card.id)
    }

    @Test fun distantAndInvalidPlacesOrFixesProduceNoSuggestion() {
        val card = NearbyCard("1", "DNS")
        assertTrue(matchNearbyCards(listOf(card), precise, listOf(place(point.latitude + 0.1, "DNS"))).isEmpty())
        assertTrue(matchNearbyCards(listOf(card), GeoFix(point, 3000f), listOf(place(point.latitude, "DNS"))).isEmpty())
        assertTrue(matchNearbyCards(listOf(card), precise, listOf(NearbyPlace(GeoPoint(91.0, 0.0), listOf("DNS")))).isEmpty())
    }

    @Test fun queryUsesOnlyRoundedAreaAndStaticCategories() {
        val rounded = roundedSearchPoint(point)
        assertEquals(55.04, rounded.latitude, 0.0001)
        assertEquals(82.92, rounded.longitude, 0.0001)
        val query = overpassQuery(point)
        assertTrue(query.contains("55.04,82.92"))
        assertFalse(query.contains("55.0371"))
        assertFalse(query.contains("82.9184"))
        assertTrue(query.contains("[shop][brand]"))
    }

    @Test fun nodesAndWayCentresAreParsedWithoutExtraTags() {
        val json = JSONObject("""{"elements":[
          {"type":"node","lat":55.01,"lon":82.91,"tags":{"name":"Пятёрочка","brand:en":"Pyaterochka","phone":"secret"}},
          {"type":"way","center":{"lat":55.02,"lon":82.92},"tags":{"brand":"Пятёрочка"}},
          {"type":"node","lat":999,"lon":0,"tags":{"name":"Пятёрочка"}},
          {"type":"node","lat":55.02,"lon":82.92,"tags":{"shop":"supermarket"}}
        ]}""")
        val result = parseNearbyPlaces(json)
        assertEquals(2, result.size)
        assertEquals(listOf("Pyaterochka", "Пятёрочка"), result.first().names)
        assertEquals(GeoPoint(55.02,82.92), result[1].point)
    }
}
