package protect.card_locker

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import protect.card_locker.nearby.*

class NearbyLookupTest {
    private val point = GeoPoint(55.01, 82.91)
    private val fix = GeoFix(point, 15f)
    private val card = NearbyCard("1", "Пятёрочка")
    private val distant = NearbyPlace(GeoPoint(55.0163, 82.91), listOf("Пятёрочка"))
    private val closer = NearbyPlace(GeoPoint(55.0115, 82.91), listOf("Pyaterochka"))
    private val origin = "https://nest.example"
    private class Fixture {
        var now = 100_000L
        val lookup = NearbyLookup { now }
        var offlineResult: OfflineResult? = null
        var serverResult: ServerNearbyResult? = null
        var overpassResult = emptyList<NearbyPlace>()
        var offlineCalls = 0
        var serverCalls = 0
        var overpassCalls = 0
        var geoapifyCalls = 0
        suspend fun find(fix: GeoFix, cards: List<NearbyCard>, origin: String?,
                         offlineOnly: Boolean = false, force: Boolean = false) =
            lookup.find(fix, offlineOnly, cards, origin, true, force,
                offline = { offlineCalls++; offlineResult },
                server = { _, area ->
                    serverCalls++
                    assertEquals(roundedSearchPoint(fix.point), area)
                    serverResult ?: error("server unavailable")
                },
                overpass = { overpassCalls++; overpassResult },
                geoapify = { geoapifyCalls++; null })
    }
    private fun Fixture.withOfflineAndServer() = apply {
        offlineResult = OfflineResult(listOf(distant), emptyList())
        serverResult = ServerNearbyResult(true, listOf(distant, closer), listOf("test"))
    }

    @Test fun configuredServerUsesCloserOperatorPointInsteadOfOfflineSnapshot() = runBlocking {
        val f = Fixture().withOfflineAndServer()
        val result = f.find(fix, listOf(card), origin)
        assertEquals(NearbySource.SERVER, result.source)
        assertEquals(distanceMeters(point, closer.point), distancesToNearbyStores(listOf(card), fix, result.places).getValue("1"), 0.001)
        assertEquals(1, f.serverCalls)
        assertEquals(0, f.offlineCalls)
        assertEquals(0, f.overpassCalls)
    }

    @Test fun coveredEmptyServerDoesNotReintroduceDeletedOfflinePoints() = runBlocking {
        val f = Fixture().withOfflineAndServer()
        f.serverResult = ServerNearbyResult(true, emptyList(), emptyList())
        val result = f.find(fix, listOf(card), origin)
        assertEquals(NearbySource.SERVER, result.source)
        assertTrue(result.places.isEmpty())
        assertEquals(0, f.offlineCalls)
        assertEquals(0, f.overpassCalls)
    }

    @Test fun serverFailureUsesDownloadedPack() = runBlocking {
        val f = Fixture().withOfflineAndServer()
        f.serverResult = null
        val result = f.find(fix, listOf(card), origin)
        assertEquals(NearbySource.OFFLINE, result.source)
        assertEquals(listOf(distant), result.places)
        assertEquals(1, f.serverCalls)
        assertEquals(0, f.overpassCalls)
    }

    @Test fun offlineOnlyAndUnconfiguredServerKeepLocalSearchPrivate() = runBlocking {
        val f = Fixture().withOfflineAndServer()
        assertEquals(NearbySource.OFFLINE, f.find(fix, listOf(card), origin, offlineOnly = true, force = true).source)
        assertEquals(NearbySource.OFFLINE, f.find(fix, listOf(card), null).source)
        assertEquals(0, f.serverCalls)
        assertEquals(0, f.overpassCalls)
        assertEquals(0, f.geoapifyCalls)
        f.offlineResult = null
        assertEquals(NearbyStatus.NO_OFFLINE_PACK, f.find(fix, listOf(card), origin, offlineOnly = true).status)
        assertEquals(0, f.serverCalls)
    }

    @Test fun uncoveredServerFallsBackToOfflineIfAvailable() = runBlocking {
        val f = Fixture().withOfflineAndServer()
        f.serverResult = ServerNearbyResult(false, emptyList(), emptyList())
        assertEquals(NearbySource.OFFLINE, f.find(fix, listOf(card), origin).source)
        assertEquals(1, f.serverCalls)
        assertEquals(1, f.offlineCalls)
    }

    @Test fun buttonRefreshBypassesFreshServerCacheAndReturnsCorrection() = runBlocking {
        val f = Fixture().withOfflineAndServer()
        f.serverResult = ServerNearbyResult(true, listOf(distant), listOf("test"))
        assertEquals(listOf(distant), f.find(fix, listOf(card), origin).places)
        f.now += 6_000
        f.serverResult = ServerNearbyResult(true, listOf(closer), listOf("test"))
        assertEquals(listOf(distant), f.find(fix, listOf(card), origin).places)
        assertEquals(1, f.serverCalls)
        assertEquals(listOf(closer), f.find(fix, listOf(card), origin, force = true).places)
        assertEquals(2, f.serverCalls)
        // Rapid repeated clicks are coalesced by the short manual-request cooldown.
        assertEquals(listOf(closer), f.find(fix, listOf(card), origin, force = true).places)
        assertEquals(2, f.serverCalls)
    }

    @Test fun automaticServerCacheExpiresAfterFiveMinutes() = runBlocking {
        val f = Fixture().withOfflineAndServer()
        f.find(fix, listOf(card), origin)
        f.now += 300_000
        f.serverResult = ServerNearbyResult(true, listOf(closer), listOf("test"))
        assertEquals(listOf(closer), f.find(fix, listOf(card), origin).places)
        assertEquals(2, f.serverCalls)
    }

    @Test fun forcedRefreshRespectsPublicOverpassRateLimit() = runBlocking {
        val f = Fixture().apply { overpassResult = listOf(distant) }
        assertEquals(listOf(distant), f.find(fix, listOf(card), null).places)
        f.overpassResult = listOf(closer)
        f.now += 6_000
        assertEquals(listOf(distant), f.find(fix, listOf(card), null, force = true).places)
        assertEquals(1, f.overpassCalls)
        f.now += 90_000
        assertEquals(listOf(closer), f.find(fix, listOf(card), null, force = true).places)
        assertEquals(2, f.overpassCalls)
    }
}
