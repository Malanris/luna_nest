package protect.card_locker.cardlogo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/** User selected, device-local family card decoration. Never a shared payload or export. */
object FamilyLogoOverrides {
    private const val MAX_INPUT = 8 * 1024 * 1024
    private const val MAX_SAVED = 1024 * 1024
    private const val MAX_ENTRIES = 256
    private val worker = Executors.newSingleThreadExecutor()
    private val memory = LruCache<String, Bitmap>(16)
    private val lock = Any()

    @JvmStatic fun key(server: String, account: String, family: String, card: String): String =
        logoSha256(listOf(server, account, family, card).joinToString("\u0000").toByteArray())

    private fun dir(context: Context) = File(context.noBackupFilesDir, "nest_family_icon_overrides_v1")
    private fun file(context: Context, key: String) = File(dir(context), "$key.png")
    private fun validKey(key: String) = key.matches(Regex("[a-f0-9]{64}"))

    @JvmStatic fun bitmap(context: Context, key: String?): Bitmap? {
        if (key == null || !validKey(key)) return null
        synchronized(lock) { memory.get(key)?.let { return it } }
        return try {
            val f = file(context, key)
            if (f.length() !in 1..MAX_SAVED.toLong()) null else
                BrandLogos.decodeThumbnail(f.readBytes())?.also { synchronized(lock) { memory.put(key, it) } }
        } catch (_: Exception) { null }
    }

    fun interface Result { fun complete(ok: Boolean) }
    @JvmStatic fun choose(context: Context, key: String, uri: Uri, callback: Result) {
        val app = context.applicationContext
        if (!validKey(key)) { callback.complete(false); return }
        worker.execute {
            val ok = try {
                val bytes = app.contentResolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (out.size() + n > MAX_INPUT) throw IOException("image too large")
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                } ?: throw IOException("image unavailable")
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                require(bounds.outWidth in 1..12000 && bounds.outHeight in 1..12000 &&
                    bounds.outMimeType in setOf("image/png", "image/jpeg", "image/webp"))
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample }))
                val encoded = ByteArrayOutputStream().use { out ->
                    require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                    out.toByteArray()
                }
                require(encoded.size <= MAX_SAVED)
                val directory = dir(app)
                if (!directory.exists() && !directory.mkdirs()) throw IOException("storage unavailable")
                val target = file(app, key)
                if (!target.exists() && directory.listFiles()?.count { it.name.matches(Regex("[a-f0-9]{64}\\.png")) }
                    ?.let { it >= MAX_ENTRIES } == true) throw IOException("too many icon overrides")
                val atomic = AtomicFile(target)
                val stream = atomic.startWrite()
                try { stream.write(encoded); atomic.finishWrite(stream) }
                catch (e: Exception) { atomic.failWrite(stream); throw e }
                synchronized(lock) { memory.put(key, bitmap) }
                BrandLogos.notifyChange(app)
                true
            } catch (_: Exception) { false }
            Handler(Looper.getMainLooper()).post { callback.complete(ok) }
        }
    }

    @JvmStatic fun remove(context: Context, key: String) {
        if (!validKey(key)) return
        val app = context.applicationContext
        worker.execute {
            AtomicFile(file(app, key)).delete()
            synchronized(lock) { memory.remove(key) }
            BrandLogos.notifyChange(app)
        }
    }
}
