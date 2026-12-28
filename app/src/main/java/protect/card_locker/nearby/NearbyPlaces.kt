package protect.card_locker.nearby

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.resume

internal enum class NearbyStatus { IDLE, SEARCHING, READY, NO_LOCATION, IMPRECISE, UNAVAILABLE, NO_OFFLINE_PACK }
internal enum class NearbySource { OVERPASS, GEOAPIFY, OFFLINE, SERVER }
internal data class NearbyState(
    val status: NearbyStatus = NearbyStatus.IDLE,
    val fix: GeoFix? = null,
    val places: List<NearbyPlace> = emptyList(),
    val source: NearbySource? = null,
    val packs: List<OfflinePack> = emptyList(),
    val attributions: List<String> = emptyList(),
    val truncated: Boolean = false,
)
internal fun hasNearbyPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

/** Foreground owner supplies cancellation; neither a background service nor a location history is used. */
@SuppressLint("MissingPermission")
internal suspend fun currentFix(context: Context): GeoFix? {
    if (!hasNearbyPermission(context)) return null
    val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val providers = runCatching { manager.getProviders(true) }.getOrDefault(emptyList())
        .filter { it == "fused" || it == LocationManager.NETWORK_PROVIDER || (fine && it == LocationManager.GPS_PROVIDER) }
        .sortedBy { when (it) { "fused" -> 0; LocationManager.NETWORK_PROVIDER -> 1; else -> 2 } }
    val last = providers.mapNotNull { provider ->
        runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
    }.filter { location ->
        val age = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        age in 0..120_000_000_000L && location.hasAccuracy() && location.accuracy.isFinite()
    }.minByOrNull { it.accuracy }
    val location = last ?: providers.firstNotNullOfOrNullSuspend { provider ->
        withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine<Location?> { continuation ->
                val cancel = CancellationSignal()
                continuation.invokeOnCancellation { cancel.cancel() }
                try {
                    LocationManagerCompat.getCurrentLocation(manager, provider, cancel,
                        ContextCompat.getMainExecutor(context)) { location ->
                        if (continuation.isActive) continuation.resume(location)
                    }
                } catch (_: SecurityException) {
                    if (continuation.isActive) continuation.resume(null)
                } catch (_: IllegalArgumentException) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }
    }
    return location?.takeIf { it.hasAccuracy() }?.let { GeoFix(GeoPoint(it.latitude, it.longitude), it.accuracy) }
}

private suspend inline fun <T, R : Any> Iterable<T>.firstNotNullOfOrNullSuspend(transform: (T) -> R?): R? {
    for (item in this) transform(item)?.let { return it }
    return null
}

private const val ENDPOINT = "https://overpass.private.coffee/api/interpreter"
private const val MAX_BYTES = 2_500_000
private const val MAX_PLACES = 2500

/** Query contains store categories and only a rounded ~1 km grid centre. Never add card data here. */
internal fun overpassQuery(point: GeoPoint): String {
    val cell = roundedSearchPoint(point)
    val around = "(around:3500,${cell.latitude},${cell.longitude})"
    return "[out:json][timeout:12];(" +
        "nwr[shop][name]$around;nwr[shop][brand]$around;" +
        "nwr[amenity~\"^(pharmacy|fuel|restaurant|fast_food|cafe|bank|cinema)$\"][name]$around;" +
        "nwr[amenity~\"^(pharmacy|fuel|restaurant|fast_food|cafe|bank|cinema)$\"][brand]$around;" +
        ");out center $MAX_PLACES;"
}

internal fun parseNearbyPlaces(json: JSONObject): List<NearbyPlace> {
    if (json.has("remark")) throw IllegalStateException("Incomplete Overpass response")
    val rows = json.getJSONArray("elements")
    return buildList {
        for (i in 0 until minOf(rows.length(), MAX_PLACES)) {
            val row = rows.optJSONObject(i) ?: continue
            val coord = row.optJSONObject("center") ?: row
            val point = GeoPoint(coord.optDouble("lat", Double.NaN), coord.optDouble("lon", Double.NaN))
            val tags = row.optJSONObject("tags") ?: continue
            val names = listOf("brand", "brand:ru", "brand:en", "name", "name:ru", "name:en")
                .map { tags.optString(it, "").take(160).trim() }
                .filter(String::isNotBlank).distinct()
            if (point.valid && names.isNotEmpty()) add(NearbyPlace(point, names))
        }
    }
}

private fun queryPlaces(cell: GeoPoint): List<NearbyPlace> {
    val body = "data=" + URLEncoder.encode(overpassQuery(cell), "UTF-8")
    val conn = URL(ENDPOINT).openConnection() as HttpURLConnection
    try {
        conn.requestMethod = "POST"
        conn.connectTimeout = 8_000
        conn.readTimeout = 18_000
        conn.instanceFollowRedirects = false
        conn.doOutput = true
        conn.setRequestProperty("User-Agent", "LunaNest/0.2.6 (https://github.com/Malanris/luna_nest)")
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        conn.setRequestProperty("Accept", "application/json")
        val bytes = body.toByteArray(Charsets.UTF_8)
        conn.setFixedLengthStreamingMode(bytes.size)
        conn.outputStream.use { it.write(bytes) }
        check(conn.responseCode == 200)
        val data = conn.inputStream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                check(output.size() + count <= MAX_BYTES)
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        return parseNearbyPlaces(JSONObject(String(data, Charsets.UTF_8)))
    } finally { conn.disconnect() }
}

/** Process-local cache only, bounded to one grid cell. Rate limit protects the public map service. */
internal object NearbyPlaces {
    private val lock = Mutex()
    private data class Cache(val cell: GeoPoint, val timestamp: Long, val places: List<NearbyPlace>, val source: NearbySource)
    private var cache: Cache? = null
    private data class ServerCache(val origin: String, val cell: GeoPoint, val timestamp: Long, val result: ServerNearbyResult)
    private var serverCache: ServerCache? = null
    private var earliestServerRequest = 0L
    private var earliestRequest = 0L
    private const val CACHE_TTL = 20 * 60_000L
    private const val REQUEST_GAP = 90_000L
    private const val FAILURE_GAP = 5 * 60_000L

    suspend fun clear() = lock.withLock { cache = null; serverCache = null }

    suspend fun find(context: Context, offlineOnly: Boolean = false, cards: List<NearbyCard> = emptyList(),
                     serverOrigin: String? = null, includeAllWithinRadius: Boolean = false): NearbyState {
        val fix = try { currentFix(context) } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null } ?: return NearbyState(NearbyStatus.NO_LOCATION)
        if (!fix.point.valid || !fix.accuracyMeters.isFinite() || fix.accuracyMeters !in 0f..1800f)
            return NearbyState(NearbyStatus.IMPRECISE)
        // A covering downloaded pack is preferred; it needs no connection and never sends GPS.
        val offline = try { withContext(Dispatchers.IO) { OfflineNearbyPacks.query(context, fix.point) } }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        val offlineState = offline?.let { NearbyState(NearbyStatus.READY, fix, it.places, NearbySource.OFFLINE, it.packs) }
        suspend fun useful(places: List<NearbyPlace>) = withContext(Dispatchers.Default) {
            if (cards.isEmpty()) places.isNotEmpty()
            else if (includeAllWithinRadius) distancesToNearbyStores(cards, fix, places).isNotEmpty()
            else matchNearbyCards(cards, fix, places).isNotEmpty()
        }
        if (offlineState != null && (offlineOnly || useful(offlineState.places))) return offlineState
        if (offlineOnly) return NearbyState(NearbyStatus.NO_OFFLINE_PACK, fix)
        val cell = roundedSearchPoint(fix.point)
        return lock.withLock {
            val now = SystemClock.elapsedRealtime()
            // Server results are cached independently of third-party providers. A configured
            // server is contacted first; the exact fix and card names never leave the device.
            var serverState: NearbyState? = null
            if (serverOrigin != null) {
                val cachedServer = serverCache?.takeIf {
                    it.origin == serverOrigin && it.cell == cell && now - it.timestamp in 0..CACHE_TTL
                }
                var result = cachedServer?.result
                if (result == null && now >= earliestServerRequest) {
                    earliestServerRequest = now + REQUEST_GAP
                    try {
                        val fetched = withContext(Dispatchers.IO) { ServerNearbyPlaces(serverOrigin).search(cell) }
                        result = fetched
                        serverCache = ServerCache(serverOrigin, cell, SystemClock.elapsedRealtime(), fetched)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { earliestServerRequest = SystemClock.elapsedRealtime() + FAILURE_GAP }
                }
                if (result != null && (result.covered || result.places.isNotEmpty())) {
                    serverState = NearbyState(NearbyStatus.READY, fix, result.places, NearbySource.SERVER,
                        attributions = result.attributions, truncated = result.truncated)
                    if (useful(result.places)) return@withLock serverState
                }
            }
            val cached = cache?.takeIf { it.cell == cell && now - it.timestamp in 0..CACHE_TTL }
            var primary = cached?.let { NearbyState(NearbyStatus.READY, fix, it.places, it.source) }
            if (primary != null && (useful(primary.places) || primary.source == NearbySource.GEOAPIFY))
                return@withLock primary
            if (cached == null && now >= earliestRequest) {
                earliestRequest = now + REQUEST_GAP
                try {
                    val places = withContext(Dispatchers.IO) { queryPlaces(cell) }
                    cache = Cache(cell, SystemClock.elapsedRealtime(), places, NearbySource.OVERPASS)
                    primary = NearbyState(NearbyStatus.READY, fix, places, NearbySource.OVERPASS)
                    if (useful(places)) return@withLock primary
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { earliestRequest = SystemClock.elapsedRealtime() + FAILURE_GAP }
            }
            // Independent provider limits: do not make a failing Overpass request before every fallback.
            val places = withContext(Dispatchers.IO) { GeoapifyPlaces.query(context, cell) }
            if (places != null) {
                cache = Cache(cell, SystemClock.elapsedRealtime(), places, NearbySource.GEOAPIFY)
                NearbyState(NearbyStatus.READY, fix, places, NearbySource.GEOAPIFY)
            } else serverState ?: primary ?: offlineState ?: NearbyState(NearbyStatus.UNAVAILABLE, fix)
        }
    }
}
