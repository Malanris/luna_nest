package protect.card_locker.nearby

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** All candidates are public map data. Only a rounded cell reaches remote providers.
 * A covered, explicitly configured server is authoritative (including removals and empty results).
 * Downloaded packs are fallback snapshots, not overlays that can undo server corrections.
 */
internal class NearbyLookup(private val clock: () -> Long) {
    private val lock = Mutex()
    private data class Cache(val cell: GeoPoint, val timestamp: Long, val places: List<NearbyPlace>, val source: NearbySource)
    private data class ServerCache(val origin: String, val cell: GeoPoint, val timestamp: Long, val result: ServerNearbyResult)
    private var cache: Cache? = null
    private var serverCache: ServerCache? = null
    private var lastServerOrigin: String? = null
    private var earliestServerRequest = 0L
    private var earliestManualServerRequest = 0L
    private var earliestRequest = 0L
    private companion object {
        const val CACHE_TTL = 20 * 60_000L
        const val SERVER_CACHE_TTL = 5 * 60_000L
        const val REQUEST_GAP = 90_000L
        const val MANUAL_SERVER_GAP = 5_000L
        const val FAILURE_GAP = 5 * 60_000L
    }

    suspend fun clear() = lock.withLock { cache = null; serverCache = null }

    suspend fun find(fix: GeoFix, offlineOnly: Boolean, cards: List<NearbyCard>, serverOrigin: String?,
                     includeAllWithinRadius: Boolean, forceRefresh: Boolean,
                     offline: suspend () -> OfflineResult?,
                     server: suspend (String, GeoPoint) -> ServerNearbyResult,
                     overpass: suspend (GeoPoint) -> List<NearbyPlace>,
                     geoapify: suspend (GeoPoint) -> List<NearbyPlace>?): NearbyState = lock.withLock {
        fun useful(places: List<NearbyPlace>) = if (cards.isEmpty()) places.isNotEmpty()
            else if (includeAllWithinRadius) distancesToNearbyStores(cards, fix, places).isNotEmpty()
            else matchNearbyCards(cards, fix, places).isNotEmpty()
        suspend fun readOffline(): NearbyState? = try {
            offline()?.let { NearbyState(NearbyStatus.READY, fix, it.places, NearbySource.OFFLINE, it.packs) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

        if (offlineOnly) return@withLock readOffline() ?: NearbyState(NearbyStatus.NO_OFFLINE_PACK, fix)
        val cell = roundedSearchPoint(fix.point)
        var serverState: NearbyState? = null
        if (serverOrigin != null) {
            if (lastServerOrigin != serverOrigin) {
                lastServerOrigin = serverOrigin
                serverCache = null
                earliestServerRequest = 0L
                earliestManualServerRequest = 0L
            }
            val now = clock()
            val cached = serverCache?.takeIf { it.origin == serverOrigin && it.cell == cell &&
                now - it.timestamp in 0 until SERVER_CACHE_TTL }
            var result = cached?.result
            val manualAllowed = forceRefresh && now >= earliestManualServerRequest
            if (manualAllowed || (result == null && now >= earliestServerRequest)) {
                // Explicit refresh bypasses the valid cache and normal 90s interval, with a
                // short separate cooldown. Public-provider rate limits are not bypassed.
                earliestServerRequest = now + REQUEST_GAP
                earliestManualServerRequest = now + MANUAL_SERVER_GAP
                try {
                    result = server(serverOrigin, cell)
                    serverCache = ServerCache(serverOrigin, cell, clock(), result)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    // Do not display a stale authoritative cache after a failed refresh.
                    result = null
                    serverCache = null
                    earliestServerRequest = clock() + FAILURE_GAP
                    earliestManualServerRequest = clock() + MANUAL_SERVER_GAP
                }
            }
            if (result != null && (result.covered || result.places.isNotEmpty())) {
                serverState = NearbyState(NearbyStatus.READY, fix, result.places, NearbySource.SERVER,
                    attributions = result.attributions, truncated = result.truncated)
                if (result.covered || useful(result.places)) return@withLock serverState
            }
        }

        val offlineState = readOffline()
        if (offlineState != null && useful(offlineState.places)) return@withLock offlineState
        val now = clock()
        val cached = cache?.takeIf { it.cell == cell && now - it.timestamp in 0 until CACHE_TTL }
        var primary = cached?.let { NearbyState(NearbyStatus.READY, fix, it.places, it.source) }
        val refreshPublic = forceRefresh && now >= earliestRequest
        if (!refreshPublic && primary != null && (useful(primary.places) || primary.source == NearbySource.GEOAPIFY))
            return@withLock primary
        if ((cached == null || refreshPublic) && now >= earliestRequest) {
            earliestRequest = now + REQUEST_GAP
            try {
                val results = overpass(cell)
                cache = Cache(cell, clock(), results, NearbySource.OVERPASS)
                primary = NearbyState(NearbyStatus.READY, fix, results, NearbySource.OVERPASS)
                if (useful(results)) return@withLock primary
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { earliestRequest = clock() + FAILURE_GAP }
        }
        val places = geoapify(cell)
        if (places != null) {
            cache = Cache(cell, clock(), places, NearbySource.GEOAPIFY)
            NearbyState(NearbyStatus.READY, fix, places, NearbySource.GEOAPIFY)
        } else serverState ?: primary ?: offlineState ?: NearbyState(NearbyStatus.UNAVAILABLE, fix)
    }
}
