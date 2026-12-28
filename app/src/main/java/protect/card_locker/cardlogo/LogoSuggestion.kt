package protect.card_locker.cardlogo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.net.URI
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/** A public merchant asset, deliberately independent of any saved card or its data. */
internal data class LogoSuggestionCapabilities(
    val maxImageBytes: Int,
    val maxImageDimension: Int,
    val licenses: List<String>,
) {
    companion object {
        internal val permitted = setOf("PD-textlogo", "Public domain", "CC0-1.0",
            "CC-BY-2.0", "CC-BY-2.5", "CC-BY-3.0", "CC-BY-4.0",
            "CC-BY-SA-2.0", "CC-BY-SA-2.5", "CC-BY-SA-3.0", "CC-BY-SA-4.0")

        fun parse(json: JSONObject): LogoSuggestionCapabilities? {
            if (!json.optBoolean("enabled")) return null
            val bytes = json.getInt("max_image_bytes")
            val dimension = json.getInt("max_image_dimension")
            require(bytes in 256..49152 && dimension in 1..256)
            val array = json.getJSONArray("licenses")
            require(array.length() in 1..32)
            val licenses = List(array.length()) { array.getString(it) }.filter { it in permitted }.distinct()
            require(licenses.isNotEmpty())
            return LogoSuggestionCapabilities(bytes, dimension, licenses)
        }
    }
}

internal data class LogoSuggestionForm(
    val brand: String,
    val aliases: String,
    val source: String,
    val license: String,
    val attribution: String,
) {
    fun payload(caps: LogoSuggestionCapabilities, png: ByteArray): JSONObject {
        val name = requireNotNull(safeBrandQuery(brand))
        require(aliases.length <= 1600)
        // The server catalog requires at least one alias; the merchant title is a valid alias.
        val names = if (aliases.isBlank()) listOf(name) else
            aliases.split(',').map { requireNotNull(safeBrandQuery(it)) }.distinct()
        require(names.size in 1..16)
        val url = source.trim()
        require(url.length in 1..1024 && url.none { it.isWhitespace() || it in "<>\"\\\\" })
        val uri = URI(url)
        require(uri.scheme == "https" && uri.rawAuthority == "commons.wikimedia.org" &&
            uri.rawQuery == null && uri.rawFragment == null &&
            uri.path.startsWith("/wiki/File:") && uri.path.length > "/wiki/File:".length &&
            uri.path.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() })
        val credit = attribution.trim()
        require(credit.length in 1..1200 &&
            credit.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() })
        require(license in caps.licenses && png.size in 1..caps.maxImageBytes)
        return JSONObject().put("brand", name).put("aliases", JSONArray(names))
            .put("source_url", url).put("license", license).put("attribution", credit)
            .put("image_base64", Base64.encodeToString(png, Base64.NO_WRAP))
    }
}

/** Encode the reviewed preview, never original image bytes/EXIF. RGB(A), only IHDR/IDAT/IEND. */
internal object PublicLogoPng {
    private const val MAX_INPUT = 8 * 1024 * 1024

    fun normalize(input: InputStream, capabilities: LogoSuggestionCapabilities): ByteArray {
        val bytes = ByteArrayOutputStream().use { out ->
            val buffer = ByteArray(4096)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(out.size() + n <= MAX_INPUT)
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth in 1..12000 && bounds.outHeight in 1..12000 &&
            bounds.outMimeType in setOf("image/png", "image/jpeg", "image/webp"))
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }))
        try {
            var limit = capabilities.maxImageDimension
            while (true) {
                val ratio = minOf(1.0, limit.toDouble() / maxOf(bitmap.width, bitmap.height))
                val width = maxOf(1, (bitmap.width * ratio).toInt())
                val height = maxOf(1, (bitmap.height * ratio).toInt())
                val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
                val png = try {
                    val pixels = IntArray(width * height)
                    scaled.getPixels(pixels, 0, width, 0, 0, width, height)
                    encode(width, height, pixels)
                } finally {
                    if (scaled !== bitmap) scaled.recycle()
                }
                if (png.size <= capabilities.maxImageBytes) return png
                require(limit > 1)
                limit = maxOf(1, limit * 3 / 4)
            }
        } finally { bitmap.recycle() }
    }

    internal fun encode(width: Int, height: Int, pixels: IntArray): ByteArray {
        require(width in 1..256 && height in 1..256 && pixels.size == width * height)
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { zip ->
            val row = ByteArray(1 + width * 4)
            val shifts = intArrayOf(16, 8, 0, 24)
            for (y in 0 until height) {
                // Filter 1 (Sub) increases compression on typical flat-colour logos.
                row[0] = 1
                val previous = IntArray(4)
                for (x in 0 until width) {
                    val value = pixels[y * width + x]
                    for ((j, shift) in shifts.withIndex()) {
                        val component = (value ushr shift) and 255
                        row[1 + x * 4 + j] = (component - previous[j]).toByte()
                        previous[j] = component
                    }
                }
                zip.write(row)
            }
        }
        val png = ByteArrayOutputStream()
        DataOutputStream(png).use { out ->
            out.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
            val header = ByteArrayOutputStream()
            DataOutputStream(header).use { h ->
                h.writeInt(width); h.writeInt(height)
                h.write(byteArrayOf(8, 6, 0, 0, 0))
            }
            chunk(out, "IHDR", header.toByteArray())
            chunk(out, "IDAT", compressed.toByteArray())
            chunk(out, "IEND", byteArrayOf())
        }
        return png.toByteArray()
    }

    private fun chunk(out: DataOutputStream, type: String, data: ByteArray) {
        val name = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply { update(name); update(data) }
        out.writeInt(data.size)
        out.write(name)
        out.write(data)
        out.writeInt(crc.value.toInt())
    }
}
