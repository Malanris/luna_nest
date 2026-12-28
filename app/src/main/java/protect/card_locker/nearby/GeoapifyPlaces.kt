package protect.card_locker.nearby

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import protect.card_locker.family.NestFamilySecrets
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection

private const val ENDPOINT = "https://api.geoapify.com/v2/places"
internal const val GEOAPIFY_MAX_PLACES = 500
private const val MAX_RESPONSE_BYTES = 4_000_000
private const val SEARCH_RADIUS_METERS = 3500
private const val DAY_MS = 86_400_000L
internal const val GEOAPIFY_ATTEMPT_GAP_MS = 5 * 60_000L
internal const val GEOAPIFY_MAX_ATTEMPTS_PER_DAY = 20
private val apiKeyPattern = Regex("[A-Za-z0-9._-]{8,128}")

// Documented categories for the public Places API. No card name or identifier is a query parameter.
private val categories = listOf(
    "commercial", "healthcare.pharmacy", "service.vehicle.fuel",
    "catering.restaurant", "catering.fast_food", "catering.cafe",
    "service.financial.bank", "entertainment.cinema"
)

/** POST body contains a rounded cell, fixed categories and limits. It never contains an API key. */
internal fun geoapifyBody(point: GeoPoint): JSONObject {
    val cell = roundedSearchPoint(point)
    return JSONObject()
        .put("categories", JSONArray(categories))
        .put("conditions", JSONArray(listOf("named")))
        .put("filter", JSONObject().put("type", "circle").put("lon", cell.longitude)
            .put("lat", cell.latitude).put("radius", SEARCH_RADIUS_METERS))
        .put("bias", JSONObject().put("type", "proximity").put("lon", cell.longitude)
            .put("lat", cell.latitude))
        .put("limit", GEOAPIFY_MAX_PLACES)
}

/** A response is a GeoJSON FeatureCollection. Extract only name, brand and point, not other POI data. */
internal fun parseGeoapifyPlaces(json: JSONObject): List<NearbyPlace> {
    require(json.optString("type") == "FeatureCollection")
    val rows = json.getJSONArray("features")
    return buildList {
        for (i in 0 until minOf(rows.length(), GEOAPIFY_MAX_PLACES)) {
            val row = rows.optJSONObject(i) ?: continue
            val props = row.optJSONObject("properties") ?: continue
            val geometry = row.optJSONObject("geometry")
            val point = if (geometry != null) {
                if (geometry.optString("type") != "Point") continue
                val coords = geometry.optJSONArray("coordinates") ?: continue
                GeoPoint(coords.optDouble(1, Double.NaN), coords.optDouble(0, Double.NaN))
            } else {
                GeoPoint(props.optDouble("lat", Double.NaN), props.optDouble("lon", Double.NaN))
            }
            if (!point.valid) continue
            val raw = props.optJSONObject("datasource")?.optJSONObject("raw")
            val keys = listOf("brand", "brand:ru", "brand:en", "name", "name:ru", "name:en")
            val names = listOfNotNull(props, raw).flatMap { source ->
                keys.mapNotNull { (source.opt(it) as? String)?.take(160)?.trim() }
            }.filter(String::isNotBlank).distinct()
            if (names.isNotEmpty()) add(NearbyPlace(point, names))
        }
    }
}

/** Timestamp-only local ledger; no location, response, account, card or API key is retained here.
 * One reservation accounts for up to 25 credits (500 places / 20) even on transport failure.
 */
internal data class GeoapifyBudget(val utcDay: Long, val attempts: Int, val nextRequestAt: Long) {
    fun reserve(now: Long): GeoapifyBudget? {
        if (now < 0 || attempts !in 0..GEOAPIFY_MAX_ATTEMPTS_PER_DAY || now < nextRequestAt) return null
        val day = now / DAY_MS
        if (day < utcDay) return null // Clock rollback must not refill the budget.
        val used = if (day == utcDay) attempts else 0
        if (used >= GEOAPIFY_MAX_ATTEMPTS_PER_DAY) return null
        return GeoapifyBudget(day, used + 1, now + GEOAPIFY_ATTEMPT_GAP_MS)
    }
}

/** Optional Geoapify fallback. Only explicit key setup enables requests.
 * The encrypted Android Keystore vault is separate from all session/family namespaces.
 * Geoapify key is never read into a UI field, logged, or placed in a URL.
 */
internal object GeoapifyPlaces {
    const val ATTRIBUTION_URL = "https://www.geoapify.com/"
    private const val VAULT_NAMESPACE = "nest_geoapify_v1"

    fun configured(context: Context): Boolean = try {
        NestFamilySecrets(context.applicationContext, VAULT_NAMESPACE).mayHaveStoredSession()
    } catch (_: Exception) { false }

    /** Empty input removes the key. Returns false on validation or storage failure. */
    @Synchronized
    fun saveApiKey(context: Context, raw: String): Boolean {
        val key = raw.trim()
        if (key.isNotEmpty() && !apiKeyPattern.matches(key)) return false
        return try {
            val vault = NestFamilySecrets(context.applicationContext, VAULT_NAMESPACE)
            if (key.isEmpty()) vault.clearSession() else vault.saveSession(key)
            true
        } catch (_: Exception) { false }
    }

    private fun budgetFile(context: Context) =
        AtomicFile(File(context.applicationContext.noBackupFilesDir, "nearby-geoapify-budget-v1.json"))

    private fun reserveBudget(context: Context): Boolean {
        val file = budgetFile(context)
        val now = System.currentTimeMillis()
        return try {
            val previous = if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) {
                val json = JSONObject(file.readFully().toString(Charsets.UTF_8))
                GeoapifyBudget(json.getLong("utcDay"), json.getInt("attempts"), json.getLong("nextRequestAt"))
            } else GeoapifyBudget(now / DAY_MS, 0, 0)
            val next = previous.reserve(now) ?: return false
            writeBudget(file, next)
            true
        } catch (_: Exception) { false }
    }

    private fun writeBudget(file: AtomicFile, value: GeoapifyBudget) {
        val bytes = JSONObject().put("utcDay", value.utcDay).put("attempts", value.attempts)
            .put("nextRequestAt", value.nextRequestAt).toString().toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    @Synchronized
    private fun authorizedAttempt(context: Context): String? {
        val key = try {
            NestFamilySecrets(context.applicationContext, VAULT_NAMESPACE).loadSession()
        } catch (_: Exception) { null } ?: return null
        if (!apiKeyPattern.matches(key) || !reserveBudget(context)) return null
        return key
    }

    /** Blocking IO. Caller uses Dispatchers.IO. Null means disabled, capped, or unavailable; empty is successful.
     * Failures are sanitized and never include API server messages, secret values or coordinates.
     */
    fun query(context: Context, point: GeoPoint): List<NearbyPlace>? {
        if (!point.valid) return null
        val key = authorizedAttempt(context) ?: return null
        return try {
            val conn = URL(ENDPOINT).openConnection() as HttpsURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 8_000
                conn.readTimeout = 18_000
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.doOutput = true
                conn.setRequestProperty("User-Agent", "LunaNest/0.2.6 (https://github.com/Malanris/luna_nest)")
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                conn.setRequestProperty("Accept", "application/json")
                // Header is supported by the documented POST API; never redirect credentials.
                conn.setRequestProperty("x-api-key", key)
                val bytes = geoapifyBody(point).toString().toByteArray(Charsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
                if (conn.responseCode != 200) return null
                val reply = conn.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        check(output.size() + count <= MAX_RESPONSE_BYTES)
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                parseGeoapifyPlaces(JSONObject(reply.toString(Charsets.UTF_8)))
            } finally { conn.disconnect() }
        } catch (_: Exception) { null }
    }
}
