package protect.card_locker.cardlogo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import android.util.Base64
import android.util.LruCache
import org.json.JSONObject
import protect.card_locker.family.normalizeNestServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.Executors

internal data class ServerBrandLogo(val id: String, val brand: String, val aliases: List<String>,
    val sha256: String, val sizeBytes: Int, val license: String, val attribution: String, val sourceUrl: String, val kind: String = "merchant_mark")

internal data class ServerLogoManifest(val logos: List<ServerBrandLogo>) {
    fun match(store: String): ServerBrandLogo? {
        val wanted = safeBrandQuery(store)?.let(::brandKey)?.takeIf(String::isNotBlank) ?: return null
        return logos.filter { logo -> (logo.aliases + logo.brand).any { brandKey(it) == wanted } }.singleOrNull()
    }
}

internal fun logoSha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

internal object ServerBrandCatalog {
    private const val MAX_LOGOS = 128
    private const val MAX_IMAGE = 64 * 1024
    private const val MAX_CATALOG = 256 * 1024
    private const val MAX_BUNDLE = 2 * 1024 * 1024
    private const val MAX_TOTAL = 5 * 1024 * 1024
    private const val REFRESH_MS = 6 * 60 * 60 * 1000L
    private const val RETRY_MS = 5 * 60 * 1000L
    private val worker = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private val inProgress = mutableSetOf<String>()
    private val lastAttempt = mutableMapOf<String, Long>()
    private val bitmaps = LruCache<String, Bitmap>(32)
    private var loadedOrigin: String? = null
    private var loadedManifest: ServerLogoManifest? = null

    internal fun parseManifest(raw: ByteArray): ServerLogoManifest {
        require(raw.size in 1..MAX_CATALOG)
        val json = JSONObject(String(raw, Charsets.UTF_8))
        require(json.getInt("schema") == 1)
        val list = json.getJSONArray("logos")
        require(list.length() <= MAX_LOGOS)
        val ids = mutableSetOf<String>()
        val logos = List(list.length()) { i ->
            val item = list.getJSONObject(i)
            val id = item.getString("id")
            require(id.matches(Regex("[a-z0-9][a-z0-9-]{0,63}")) && ids.add(id))
            val brand = requireNotNull(safeBrandQuery(item.getString("brand")))
            val aliases = item.getJSONArray("aliases")
            require(aliases.length() <= 24)
            val aliasList = List(aliases.length()) { index ->
                requireNotNull(safeBrandQuery(aliases.getString(index)))
            }
            val digest = item.getString("sha256")
            require(digest.matches(Regex("[a-f0-9]{64}")))
            val size = item.getInt("size_bytes")
            require(size in 1..MAX_IMAGE && item.getString("mime") == "image/png")
            val license = item.getString("license")
            val kind = item.optString("kind", "merchant_mark")
            require(kind in setOf("merchant_mark", "generic", "operator_provided"))
            require(if (kind == "operator_provided") license == "User-provided (not verified)"
            else license in setOf("PD-textlogo", "Public domain", "CC0-1.0",
                "CC-BY-2.0", "CC-BY-2.5", "CC-BY-3.0", "CC-BY-4.0",
                "CC-BY-SA-2.0", "CC-BY-SA-2.5", "CC-BY-SA-3.0", "CC-BY-SA-4.0"))
            // Curated reusable assets or explicitly marked owner-supplied unverified images.
            val attribution = item.getString("attribution")
            require(attribution.length in 1..1200 && attribution.none { it.isISOControl() && it != '\n' })
            val source = item.getString("source_url")
            require(source.length <= 1024 && '?' !in source &&
                if (kind == "operator_provided") source.isEmpty()
                else if (kind == "generic") license == "CC0-1.0" &&
                    source == "https://github.com/Malanris/luna_nest"
                else allowedHttpsUrl(source, "commons.wikimedia.org", "/wiki/File:") &&
                    URI(source).path.length > "/wiki/File:".length)
            ServerBrandLogo(id, brand, aliasList, digest, size, license, attribution, source, kind)
        }
        require(logos.sumOf { it.sizeBytes } <= MAX_TOTAL)
        return ServerLogoManifest(logos)
    }

    private fun directory(context: Context, origin: String): File =
        File(File(context.noBackupFilesDir, "nest_server_brand_logos_v1"), logoSha256(origin.toByteArray()))

    private fun manifestFile(dir: File) = File(dir, "catalog.json")
    private fun imageFile(dir: File, entry: ServerBrandLogo) = File(dir, "${entry.sha256}.png")

    private fun manifest(context: Context, origin: String): ServerLogoManifest? = synchronized(lock) {
        if (loadedOrigin != origin) {
            val file = manifestFile(directory(context, origin))
            loadedManifest = try {
                if (file.length() !in 1..MAX_CATALOG.toLong()) null else parseManifest(file.readBytes())
            } catch (_: Exception) { null }
            loadedOrigin = origin
        }
        loadedManifest
    }

    fun source(context: Context, store: String): ServerBrandLogo? {
        val origin = BrandLogos.serverOrigin(context) ?: return null
        if (!BrandLogos.enabled(context)) return null
        return manifest(context, origin)?.match(store)
    }

    fun bitmap(context: Context, store: String): Bitmap? {
        val origin = BrandLogos.serverOrigin(context) ?: return null
        val logo = source(context, store) ?: return null
        synchronized(lock) { bitmaps.get(logo.sha256)?.let { return it } }
        return try {
            val file = imageFile(directory(context, origin), logo)
            if (file.length() != logo.sizeBytes.toLong()) return null
            val bitmap = verifiedImage(file.readBytes(), logo) ?: return null
            synchronized(lock) { bitmaps.put(logo.sha256, bitmap) }
            bitmap
        } catch (_: Exception) { null }
    }

    internal fun verifiedImage(bytes: ByteArray, entry: ServerBrandLogo): Bitmap? {
        if (bytes.size != entry.sizeBytes || logoSha256(bytes) != entry.sha256) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..512 || bounds.outHeight !in 1..512 ||
            bounds.outMimeType != "image/png") return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun active(context: Context, origin: String) =
        BrandLogos.enabled(context) && BrandLogos.serverOrigin(context) == origin

    private fun fetch(context: Context, origin: String, path: String, limit: Int, mime: String): ByteArray {
        if (!active(context, origin)) throw IOException("disabled")
        val conn = URI(origin + path).toURL().openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 7000
            conn.readTimeout = 7000
            conn.setRequestProperty("Accept", mime)
            conn.setRequestProperty("User-Agent", "LunaNest/0.2.8")
            // No session cookies, account credentials, brand search, card details, or location.
            require(conn.responseCode == 200)
            require(conn.contentType?.substringBefore(';')?.trim() == mime)
            require(conn.contentLength <= limit)
            return conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    if (!active(context, origin)) throw IOException("disabled")
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(out.size() + n <= limit)
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
        } finally { conn.disconnect() }
    }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
    }

    /** Fetch the entire public catalogue, including all images (no card-specific choice sent). */
    fun refresh(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        val origin = BrandLogos.serverOrigin(app) ?: return
        if (!active(app, origin)) return
        val now = System.currentTimeMillis()
        val dir = directory(app, origin)
        synchronized(lock) {
            if (origin in inProgress) return
            val age = now - manifestFile(dir).lastModified()
            if (!force && age in 0L until REFRESH_MS) return
            val attempted = lastAttempt[origin]
            if (attempted != null && now - attempted in 0L until RETRY_MS) return
            lastAttempt[origin] = now
            inProgress.add(origin)
        }
        worker.execute {
            try {
                val bundle = try {
                    val bytes = fetch(app, origin, "/v1/logos/bundle", MAX_BUNDLE, "application/json")
                    JSONObject(String(bytes, Charsets.UTF_8))
                } catch (_: Exception) { null }
                val bundled = mutableMapOf<String, ByteArray>()
                val raw = if (bundle != null) {
                    val items = bundle.getJSONArray("logos")
                    require(items.length() <= MAX_LOGOS)
                    for (i in 0 until items.length()) {
                        val row = items.getJSONObject(i)
                        val id = row.getString("id")
                        val encoded = row.getString("data_base64")
                        require(encoded.length <= MAX_IMAGE * 2 && !bundled.containsKey(id))
                        bundled[id] = Base64.decode(encoded, Base64.DEFAULT)
                        row.remove("data_base64")
                    }
                    bundle.toString().toByteArray(Charsets.UTF_8)
                } else fetch(app, origin, "/v1/logos/catalog", MAX_CATALOG, "application/json")
                val next = parseManifest(raw)
                if (bundle != null) {
                    // Verify the whole response before replacing a single file.
                    next.logos.forEach { require(verifiedImage(requireNotNull(bundled[it.id]), it) != null) }
                }
                if (!dir.exists() && !dir.mkdirs()) throw IOException("unavailable")
                next.logos.distinctBy { it.sha256 }.forEach { logo ->
                    val file = imageFile(dir, logo)
                    val valid = file.length() == logo.sizeBytes.toLong() &&
                        verifiedImage(file.readBytes(), logo) != null
                    if (!valid) {
                        val bytes = bundled[logo.id] ?: fetch(app, origin, "/v1/logos/images/${logo.id}", logo.sizeBytes, "image/png")
                        require(verifiedImage(bytes, logo) != null)
                        writeAtomic(file, bytes)
                    }
                }
                if (!active(app, origin)) return@execute
                writeAtomic(manifestFile(dir), raw)
                synchronized(lock) {
                    loadedOrigin = origin
                    loadedManifest = next
                }
                val keep = next.logos.map { "${it.sha256}.png" }.toSet()
                dir.listFiles()?.filter { it.name.matches(Regex("[a-f0-9]{64}\\.png")) && it.name !in keep }
                    ?.forEach(File::delete)
                BrandLogos.notifyChange(app)
                // Bound the old origin cache. Never touch personal/family overrides.
                dir.parentFile?.listFiles()?.filter { it.isDirectory && it != dir &&
                    it.name.matches(Regex("[a-f0-9]{64}")) }?.forEach { it.deleteRecursively() }
            } catch (_: Exception) {
                // Keep previous catalogue and valid cached images, even offline.
            } finally { synchronized(lock) { inProgress.remove(origin) } }
        }
    }
}
