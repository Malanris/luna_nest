package protect.card_locker

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import protect.card_locker.nearby.*

@RunWith(RobolectricTestRunner::class)
class GeoapifyPlacesTest {
    @Test fun postsOnlyCoarseCellAndStaticCategories() {
        val raw = GeoPoint(55.0371, 82.9184)
        val body = geoapifyBody(raw)
        val filter = body.getJSONObject("filter")
        val bias = body.getJSONObject("bias")
        assertEquals("circle", filter.getString("type"))
        assertEquals(55.04, filter.getDouble("lat"), 0.0001)
        assertEquals(82.92, filter.getDouble("lon"), 0.0001)
        assertEquals(3500, filter.getInt("radius"))
        assertEquals(filter.getDouble("lat"), bias.getDouble("lat"), 0.0001)
        assertEquals(filter.getDouble("lon"), bias.getDouble("lon"), 0.0001)
        assertEquals(500, body.getInt("limit"))
        assertTrue(body.getJSONArray("categories").toString().contains("commercial"))
        assertFalse(body.toString().contains("55.0371"))
        assertFalse(body.toString().contains("82.9184"))
        assertFalse(body.has("name"))
        assertFalse(body.has("apiKey"))
        assertFalse(body.has("offset"))
    }

    @Test fun geoJsonFeaturesSupportMultiBranchMatchingAndIgnoreExtraData() {
        val json = JSONObject("""{"type":"FeatureCollection","features":[
            {"type":"Feature","geometry":{"type":"Point","coordinates":[82.918,55.0371]},
             "properties":{"name":"Пятёрочка","datasource":{"raw":{"brand:en":"Pyaterochka","phone":"secret"}}}},
            {"type":"Feature","geometry":{"type":"Point","coordinates":[82.920,55.0371]},
             "properties":{"name":"5ka","website":"secret"}},
            {"type":"Feature","geometry":{"type":"Point","coordinates":[82.917,55.0371]},
             "properties":{"name":"Магнит Косметик"}}
        ]}""")
        val places = parseGeoapifyPlaces(json)
        assertEquals(3, places.size)
        assertEquals(GeoPoint(55.0371, 82.918), places.first().point)
        assertEquals(setOf("Пятёрочка", "Pyaterochka"), places.first().names.toSet())
        assertFalse(places.flatMap { it.names }.contains("secret"))
        val cards = listOf(NearbyCard("p", "Пятерочка"), NearbyCard("m", "Магнит"))
        val fix = GeoFix(GeoPoint(55.0371, 82.918), 20f)
        assertEquals("p", matchNearbyCards(cards, fix, places).single().card.id)
        assertEquals("p", matchNearbyCards(cards, fix.copy(point = places[1].point), listOf(places[1])).single().card.id)
    }

    @Test fun malformedGeometryAndNamesAreIgnoredAndFallbackCoordinatesWork() {
        val json = JSONObject("""{"type":"FeatureCollection","features":[
            {"geometry":{"type":"Polygon","coordinates":[]},"properties":{"lat":55,"lon":82,"name":"skip"}},
            {"geometry":{"type":"Point","coordinates":[82,95]},"properties":{"name":"skip"}},
            {"geometry":{"type":"Point","coordinates":[82,55]},"properties":{"name":false}},
            {"properties":{"lat":55,"lon":82,"brand":"Лента"}}
        ]}""")
        assertEquals(listOf(NearbyPlace(GeoPoint(55.0,82.0), listOf("Лента"))), parseGeoapifyPlaces(json))
    }

    @Test fun bodyLimitsResultsAndUnexpectedResponseIsNotReportedAsSuccess() {
        val rows = JSONArray()
        repeat(505) {
            rows.put(JSONObject().put("properties", JSONObject().put("lat", 55.0)
                .put("lon", 82.0).put("name", "DNS")))
        }
        assertEquals(500, parseGeoapifyPlaces(JSONObject().put("type", "FeatureCollection").put("features", rows)).size)
        assertThrows(IllegalArgumentException::class.java) {
            parseGeoapifyPlaces(JSONObject("""{"error":"quota"}"""))
        }
        assertTrue(parseGeoapifyPlaces(JSONObject("""{"type":"FeatureCollection","features":[]}""")).isEmpty())
    }

    @Test fun missingOrInvalidApiKeyLeavesOptionalProviderDisabled() {
        val context: android.content.Context = RuntimeEnvironment.getApplication()
        assertTrue(GeoapifyPlaces.saveApiKey(context, ""))
        assertFalse(GeoapifyPlaces.configured(context))
        assertFalse(GeoapifyPlaces.saveApiKey(context, "invalid key"))
        assertFalse(GeoapifyPlaces.configured(context))
        assertNull(GeoapifyPlaces.query(context, GeoPoint(55.0,82.0)))
        assertFalse(java.io.File(context.noBackupFilesDir, "nearby-geoapify-budget-v1.json").exists())
    }

    @Test fun localQuotaChargesWorstCaseAndDoesNotRefillWithClockRollback() {
        val day = 86_400_000L
        var now = 100L * day
        var quota = GeoapifyBudget(100, 0, 0)
        repeat(GEOAPIFY_MAX_ATTEMPTS_PER_DAY) {
            quota = quota.reserve(now)!!
            assertNull(quota.reserve(now))
            now += GEOAPIFY_ATTEMPT_GAP_MS
        }
        assertEquals(20, quota.attempts)
        assertNull(quota.reserve(now))
        assertNull(quota.reserve(99L * day))
        val next = quota.reserve(101L * day)!!
        assertEquals(1, next.attempts)
        assertEquals(101L, next.utcDay)
        assertNull(next.reserve(100L * day))
    }
}
