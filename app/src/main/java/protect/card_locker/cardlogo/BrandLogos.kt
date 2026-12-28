package protect.card_locker.cardlogo

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.preference.PreferenceManager
import org.json.JSONObject
import protect.card_locker.family.normalizeNestServer
import protect.card_locker.family.NestFamilySecrets
import protect.card_locker.nearby.NEARBY_PREFS
import protect.card_locker.nearby.SERVER_ORIGIN
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Device-local, disposable cache; never part of a card payload, a photo, an export or a sync.
 * Every remote call checks explicit opt-in. A single worker prevents simultaneous API requests.
 */
object BrandLogos {
    const val ENABLED_KEY = "nest_brand_logos_enabled"
    const val REVISION_KEY = "nest_brand_logos_revision"
    const val SERVER_KEY = "nest_brand_logos_server"
    const val WIKI_KEY = "nest_brand_logos_wiki"
    @JvmStatic fun serverOrigin(context: Context): String? =
        preferences(context).getString(SERVER_KEY, null)?.let(::normalizeNestServer)
    @JvmStatic fun suggestedOrigin(context: Context): String =
        serverOrigin(context) ?: runCatching {
            NestFamilySecrets(context).loadSession()?.let { JSONObject(it).optString("server") }?.let(::normalizeNestServer)
        }.getOrNull() ?: context.getSharedPreferences(NEARBY_PREFS, Context.MODE_PRIVATE)
            .getString(SERVER_ORIGIN, null)?.let(::normalizeNestServer) ?: "https://nest.malanris.ru"
    @JvmStatic fun setServerOrigin(context: Context, value: String): Boolean {
        if (value.isBlank()) {
            preferences(context).edit().remove(SERVER_KEY).apply()
            notifyChange(context)
            return true
        }
        val normalized = normalizeNestServer(value) ?: return false
        preferences(context).edit().putString(SERVER_KEY, normalized).putBoolean(ENABLED_KEY, true).apply()
        notifyChange(context)
        refreshCatalog(context, true)
        return true
    }
    @JvmStatic fun wikiEnabled(context: Context): Boolean =
        enabled(context) && preferences(context).getBoolean(WIKI_KEY, false)
    @JvmStatic fun refreshCatalog(context: Context, force: Boolean = false) =
        ServerBrandCatalog.refresh(context, force)
    internal fun notifyChange(context: Context) {
        val p = preferences(context)
        synchronized(lock) { p.edit().putLong(REVISION_KEY, p.getLong(REVISION_KEY, 0) + 1).apply() }
    }
    private const val BACKOFF_KEY = "nest_brand_logos_backoff"
    private const val MISS_TTL = 24 * 60 * 60 * 1000L
    private const val ERROR_TTL = 5 * 60 * 1000L
    private const val MAX_DOWNLOAD = 1024 * 1024
    private const val USER_AGENT = "LunaNest/0.2.5 (https://github.com/Malanris/luna_nest)"
    private const val MAX_ENTRIES = 128
    private val pending = mutableSetOf<String>()
    private val lock = Any()
    private val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(24))
    private data class Cached(val bitmap: Bitmap, val source: LogoSource)
    private val memory = LruCache<String, Cached>(32)

    @JvmStatic fun preferences(context: Context): SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    @JvmStatic fun enabled(context: Context): Boolean = preferences(context).getBoolean(ENABLED_KEY, false)
    @JvmStatic fun setEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(ENABLED_KEY, enabled).apply()
    }

    private fun directory(context: Context) = File(context.cacheDir, "nest_brand_logos_v1")
    private fun metadata(directory: File, key: String) = File(directory, "$key.json")
    private fun image(directory: File, key: String) = File(directory, "$key.png")
    private fun miss(directory: File, key: String) = File(directory, "$key.miss")
    private fun key(raw: String): String? = safeBrandQuery(raw)?.let(::hashedBrand)

    internal fun validUntil(now: Long, expires: Long): Boolean = expires > now && expires - now <= MISS_TTL

    private fun load(context: Context, raw: String): Cached? {
        if (!wikiEnabled(context)) return null
        val key = key(raw) ?: return null
        synchronized(lock) { memory.get(key)?.let { return it } }
        return try {
            val dir = directory(context)
            val metaFile = metadata(dir, key)
            val imageFile = image(dir, key)
            if (metaFile.length() !in 1..8192 || imageFile.length() !in 1..MAX_DOWNLOAD.toLong()) return null
            val meta = JSONObject(metaFile.readText())
            val source = LogoSource(meta.getString("image"), meta.getString("page"), meta.getString("license"))
            if (!allowedLogoImageUrl(source.imageUrl) ||
                !allowedHttpsUrl(source.pageUrl, "commons.wikimedia.org", "/wiki/File:")) return null
            val bitmap = decodeThumbnail(imageFile.readBytes()) ?: return null
            synchronized(lock) { memory.put(key, Cached(bitmap, source)) }
            Cached(bitmap, source)
        } catch (_: Exception) { null }
    }

    @JvmStatic fun cachedBitmap(context: Context, store: String): Bitmap? =
        ServerBrandCatalog.bitmap(context, store) ?: load(context, store)?.bitmap
    @JvmStatic fun sourcePage(context: Context, store: String): String? =
        ServerBrandCatalog.source(context, store)?.sourceUrl ?: load(context, store)?.source?.pageUrl
    @JvmStatic fun sourceLicense(context: Context, store: String): String? =
        ServerBrandCatalog.source(context, store)?.license ?: load(context, store)?.source?.license
    @JvmStatic fun sourceAttribution(context: Context, store: String): String? =
        ServerBrandCatalog.source(context, store)?.attribution
    @JvmStatic fun sourceIsGeneric(context: Context, store: String): Boolean =
        ServerBrandCatalog.source(context, store)?.kind == "generic"
    @JvmStatic fun sourceIsOperatorProvided(context: Context, store: String): Boolean =
        ServerBrandCatalog.source(context, store)?.kind == "operator_provided"

    /** Save/open only; never queue lookup from every visible row or RecyclerView bind. */
    @JvmStatic fun fetchIfEnabled(context: Context, store: String, force: Boolean = false) {
        val app = context.applicationContext
        if (!enabled(app)) return
        refreshCatalog(app, force)
        // Do not leak a merchant search while the separately opted-in server catalogue may match.
        if (!wikiEnabled(app) || ServerBrandCatalog.source(app, store) != null) return
        if (serverOrigin(app) != null && !force) return
        val query = safeBrandQuery(store) ?: return
        val key = hashedBrand(query)
        val now = System.currentTimeMillis()
        if (load(app, query) != null || preferences(app).getLong(BACKOFF_KEY, 0) > now) return
        if (!force && try { validUntil(now, miss(directory(app), key).readText().trim().toLong()) } catch (_: Exception) { false }) return
        synchronized(lock) { if (!pending.add(key)) return }
        try {
            executor.execute {
                var retry = ERROR_TTL
                try {
                    if (!wikiEnabled(app) || preferences(app).getLong(BACKOFF_KEY, 0) > System.currentTimeMillis()) return@execute
                    val source = BrandLogoLookup.find(query) {
                        JSONObject(String(download(app, it, MAX_DOWNLOAD), Charsets.UTF_8))
                    }
                    val dir = directory(app)
                    if (source != null) {
                        val bitmap = decodeThumbnail(download(app, source.imageUrl, MAX_DOWNLOAD))
                        if (bitmap != null && wikiEnabled(app)) {
                            writeCache(dir, key, bitmap, source)
                            synchronized(lock) { memory.put(key, Cached(bitmap, source)) }
                            miss(dir, key).delete()
                            // Wake only active UI observers; no card/user data in preference key/value.
                            val p = preferences(app)
                            p.edit().putLong(REVISION_KEY, p.getLong(REVISION_KEY, 0) + 1).apply()
                            prune(dir)
                            return@execute
                        }
                    }
                    retry = MISS_TTL
                } catch (e: RateLimited) {
                    preferences(app).edit().putLong(BACKOFF_KEY, System.currentTimeMillis() + e.delayMillis).apply()
                } catch (_: Exception) {
                    // Automatic lookup must never interrupt adding/viewing a loyalty card.
                } finally {
                    synchronized(lock) { pending.remove(key) }
                }
                if (wikiEnabled(app)) try {
                    val dir = directory(app)
                    dir.mkdirs()
                    miss(dir, key).writeText((System.currentTimeMillis() + retry).toString())
                    prune(dir)
                } catch (_: Exception) { /* Best effort only. */ }
            }
        } catch (_: RuntimeException) {
            synchronized(lock) { pending.remove(key) }
        }
    }

    private class RateLimited(val delayMillis: Long) : IOException()

    private fun download(context: Context, address: String, limit: Int): ByteArray {
        if (!wikiEnabled(context)) throw IOException("disabled")
        if (!(allowedHttpsUrl(address, "www.wikidata.org", "/w/api.php") ||
            allowedHttpsUrl(address, "commons.wikimedia.org", "/w/api.php") ||
            allowedLogoImageUrl(address))) throw IOException("unsupported host")
        val connection = URI(address).toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", if (allowedLogoImageUrl(address)) "image/png,image/jpeg,image/webp" else "application/json")
            val status = connection.responseCode
            if (status == 429 || status == 503) {
                val seconds = connection.getHeaderField("Retry-After")?.toLongOrNull() ?: 900
                throw RateLimited(seconds.coerceIn(900, 86_400) * 1000)
            }
            if (status != 200) throw IOException("HTTP error")
            if (connection.contentLength > limit) throw IOException("response too large")
            return connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    if (!wikiEnabled(context)) throw IOException("disabled")
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > limit) throw IOException("response too large")
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
        } finally { connection.disconnect() }
    }

    internal fun decodeThumbnail(bytes: ByteArray): Bitmap? {
        if (bytes.size !in 1..MAX_DOWNLOAD) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..2048 || bounds.outHeight !in 1..2048 ||
            bounds.outMimeType !in setOf("image/png", "image/jpeg", "image/webp")) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun writeCache(dir: File, key: String, bitmap: Bitmap, source: LogoSource) {
        if (!dir.exists() && !dir.mkdirs()) throw IOException("cache unavailable")
        val pngTemp = File(dir, "$key.png.tmp")
        val metaTemp = File(dir, "$key.json.tmp")
        try {
            pngTemp.outputStream().use { if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("encode failed") }
            if (pngTemp.length() > MAX_DOWNLOAD) throw IOException("thumbnail too large")
            metaTemp.writeText(JSONObject().put("image", source.imageUrl).put("page", source.pageUrl).put("license", source.license).toString())
            if (!pngTemp.renameTo(image(dir, key)) || !metaTemp.renameTo(metadata(dir, key))) throw IOException("write failed")
        } finally { pngTemp.delete(); metaTemp.delete() }
    }

    private fun prune(dir: File) {
        // Only our disposable cache files, never user card images.
        val entries = dir.listFiles()?.filter { it.name.matches(Regex("[a-f0-9]{64}\\.(?:json|miss)")) }
            ?.sortedByDescending(File::lastModified).orEmpty()
        entries.drop(MAX_ENTRIES).forEach {
            val key = it.name.substringBefore('.')
            metadata(dir, key).delete(); image(dir, key).delete(); miss(dir, key).delete()
            synchronized(lock) { memory.remove(key) }
        }
    }
}
