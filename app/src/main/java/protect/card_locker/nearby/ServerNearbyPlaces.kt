package protect.card_locker.nearby

import android.content.Context
import org.json.JSONObject
import protect.card_locker.family.normalizeNestServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** Public map data only. Transport is independent of family authentication and contains no card
 * metadata, account identifiers, or precise location. Catalog requests do not include location. */
internal data class ServerNearbyPack(
    val id: String, val city: String, val region: String, val source: String, val license: String,
    val attribution: String, val bounds: List<Double>, val sha256: String, val sizeBytes: Long,
    val generatedAt: String, val sourceRelease: String,
) {
    fun contains(point: GeoPoint): Boolean = point.valid &&
        point.latitude in bounds[0]..bounds[2] && point.longitude in bounds[1]..bounds[3]
    fun matches(pack: OfflinePack): Boolean = id == pack.id && source == pack.source &&
        region == pack.region && license == pack.license && attribution == pack.attribution &&
        generatedAt == pack.generatedAt && sourceRelease == pack.sourceRelease &&
        bounds == listOf(pack.south, pack.west, pack.north, pack.east)
}

internal data class ServerNearbyResult(
    val covered: Boolean, val places: List<NearbyPlace>, val attributions: List<String>,
    val truncated: Boolean = false,
)

internal fun suggestedNearbyCities(packs: List<ServerNearbyPack>, point: GeoPoint?): Set<String> =
    if (point == null) emptySet() else packs.filter { it.contains(point) }.map { it.city }.toSet()

private val digestPattern = Regex("[a-f0-9]{64}")
private const val MAX_CATALOG = 512
private const val MAX_PLACES = 5_000
private const val MAX_JSON_BYTES = 6_000_000
private const val MAX_CATALOG_BYTES = 2_000_000
private const val MAX_PACK_BYTES = 32L * 1024 * 1024

private fun checkedText(json: JSONObject, field: String, max: Int): String {
    val value = json.get(field) as? String ?: error("invalid text")
    require(value.isNotBlank() && value.length <= max && value.none(Char::isISOControl))
    return value
}
private fun checkedNumber(value: Any?): Double {
    val number = (value as? Number)?.toDouble() ?: error("invalid number")
    require(number.isFinite())
    return number
}
private fun requireSchema(json: JSONObject) { require(json.get("schema") == 1) }

internal fun parseNearbyCatalog(json: JSONObject): List<ServerNearbyPack> {
    requireSchema(json)
    val packs = json.getJSONArray("packs")
    require(packs.length() <= MAX_CATALOG)
    val result = (0 until packs.length()).map { i ->
        val pack = packs.getJSONObject(i)
        val id = checkedText(pack, "id", 64)
        val sha = checkedText(pack, "sha256", 64)
        val source = checkedText(pack, "source", 16)
        val region = checkedText(pack, "region", 120)
        val city = if (pack.has("city")) checkedText(pack, "city", 120) else region
        val license = checkedText(pack, "license", 80)
        require(source == "geofabrik" && license == "ODbL-1.0" ||
            source == "overture" && license in setOf("CDLA-Permissive-2.0", "CC0-1.0"))
        require(id.matches(digestPattern) && sha.matches(digestPattern))
        require(id == OfflineNearbyPacks.idFor(source, region, license))
        val size = checkedNumber(pack.get("size_bytes"))
        require(size in 1.0..MAX_PACK_BYTES.toDouble() && size == size.toLong().toDouble())
        val bounds = pack.getJSONArray("bounds")
        require(bounds.length() == 4)
        val b = (0..3).map { checkedNumber(bounds.get(it)) }
        require(GeoPoint(b[0], b[1]).valid && GeoPoint(b[2], b[3]).valid &&
            b[0] < b[2] && b[1] < b[3])
        ServerNearbyPack(id, city, region, source, license, checkedText(pack, "attribution", 1000),
            b, sha, size.toLong(), checkedText(pack, "generated_at", 80),
            if (pack.isNull("source_release") || pack.optString("source_release").isEmpty()) "" else checkedText(pack, "source_release", 100))
    }
    require(result.map { it.id }.distinct().size == result.size)
    return result
}

internal fun nearbyServerSearchBody(point: GeoPoint): JSONObject {
    val cell = roundedSearchPoint(point)
    return JSONObject().put("lat", cell.latitude).put("lon", cell.longitude).put("radius_m", 3500)
}

internal fun parseNearbyServerResult(json: JSONObject): ServerNearbyResult {
    requireSchema(json)
    val covered = json.get("covered") as? Boolean ?: error("invalid coverage")
    val rows = json.getJSONArray("places")
    require(rows.length() <= MAX_PLACES)
    val result = (0 until rows.length()).map { i ->
        val row = rows.getJSONObject(i)
        val point = GeoPoint(checkedNumber(row.get("lat")), checkedNumber(row.get("lon")))
        require(point.valid)
        val names = row.getJSONArray("names")
        require(names.length() in 1..6)
        NearbyPlace(point, (0 until names.length()).map {
            val name = names.get(it) as? String ?: error("invalid name")
            require(name.isNotBlank() && name.length <= 160 && name.none(Char::isISOControl))
            name.trim()
        }.distinct())
    }
    val rawAttributions = json.getJSONArray("attributions")
    require(rawAttributions.length() <= MAX_CATALOG)
    val attributions = (0 until rawAttributions.length()).map {
        val value = rawAttributions.get(it) as? String ?: error("invalid attribution")
        require(value.isNotBlank() && value.length <= 1500 && value.none(Char::isISOControl))
        value
    }.distinct()
    require(result.isEmpty() || attributions.isNotEmpty())
    val truncated = if (json.has("truncated")) json.get("truncated") as? Boolean
        ?: error("invalid truncation flag") else false
    return ServerNearbyResult(covered, result, attributions, truncated)
}

internal fun copyVerifiedPack(input: InputStream, file: File, pack: ServerNearbyPack,
                              checkActive: () -> Unit = {}) {
    val digest = MessageDigest.getInstance("SHA-256")
    var total = 0L
    file.outputStream().buffered().use { output ->
        val buffer = ByteArray(8192)
        while (true) {
            checkActive()
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            require(total <= pack.sizeBytes && total <= MAX_PACK_BYTES)
            digest.update(buffer, 0, n)
            output.write(buffer, 0, n)
        }
    }
    val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    require(total == pack.sizeBytes && hash == pack.sha256)
}

/** All redirects disabled, HTTPS-only origin, fixed paths, no credentials. Blocking IO. */
internal class ServerNearbyPlaces(rawUrl: String) {
    val origin = requireNotNull(normalizeNestServer(rawUrl))

    private fun connect(path: String, method: String, body: JSONObject? = null): HttpsURLConnection {
        val connection = URL(origin + path).openConnection() as HttpsURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 8_000
            connection.readTimeout = 18_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "LunaNest/0.2.7")
            // Prevent the HTTP stack from transparently decoding raw gzip pack bytes.
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("Accept", if (path.startsWith("/v1/nearby/packs/")) "application/gzip" else "application/json")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            check(connection.responseCode == 200)
            return connection
        } catch (e: Exception) {
            connection.disconnect()
            throw e
        }
    }

    private fun json(path: String, method: String, limit: Int, body: JSONObject? = null): JSONObject {
        val connection = connect(path, method, body)
        try {
            val bytes = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(out.size() + count <= limit)
                    out.write(buffer, 0, count)
                }
                out.toByteArray()
            }
            return JSONObject(bytes.toString(Charsets.UTF_8))
        } finally { connection.disconnect() }
    }

    fun catalog(): List<ServerNearbyPack> = parseNearbyCatalog(json("/v1/nearby/catalog", "GET", MAX_CATALOG_BYTES))
    fun search(point: GeoPoint): ServerNearbyResult =
        parseNearbyServerResult(json("/v1/nearby/search", "POST", MAX_JSON_BYTES, nearbyServerSearchBody(point)))

    fun download(context: Context, pack: ServerNearbyPack, checkActive: () -> Unit = {}): OfflinePack {
        require(pack.id.matches(digestPattern))
        require(pack.sizeBytes in 1..MAX_PACK_BYTES)
        val file = File.createTempFile("nearby-download-", ".jsonl.gz", context.cacheDir)
        try {
            checkActive()
            val connection = connect("/v1/nearby/packs/${pack.id}", "GET")
            try {
                connection.inputStream.use { input -> copyVerifiedPack(input, file, pack, checkActive) }
            } finally { connection.disconnect() }
            checkActive()
            return file.inputStream().use { OfflineNearbyPacks.importStream(context, it, pack, checkActive) }
        } finally { file.delete() }
    }
}
