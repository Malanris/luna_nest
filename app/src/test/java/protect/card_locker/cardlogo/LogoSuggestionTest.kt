package protect.card_locker.cardlogo

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogoSuggestionTest {
    private val caps = LogoSuggestionCapabilities(49152, 256, listOf("PD-textlogo", "CC0-1.0"))
    private val form = LogoSuggestionForm("Test Merchant", "Test Market, Test Shop",
        "https://commons.wikimedia.org/wiki/File:Merchant.svg", "PD-textlogo", "Public logo author")

    @Test fun onlyExplicitMerchantFieldsAreSent() {
        val png = PublicLogoPng.encode(1, 1, intArrayOf(-1))
        val body = form.payload(caps, png)
        assertEquals(setOf("brand", "aliases", "source_url", "license", "attribution", "image_base64"),
            body.keys().asSequence().toSet())
        assertEquals("Test Merchant", body.getString("brand"))
        assertEquals("Test Shop", body.getJSONArray("aliases").getString(1))
        assertArrayEquals(png, Base64.decode(body.getString("image_base64"), Base64.DEFAULT))
        assertEquals("Test Merchant", form.copy(aliases = "").payload(caps, png).getJSONArray("aliases").getString(0))
    }

    @Test fun invalidFieldsAndUnknownServerContractAreRejected() {
        val png = PublicLogoPng.encode(1, 1, intArrayOf(-1))
        listOf(form.copy(brand = "0790000000000004"), form.copy(aliases = "john@example.test"),
            form.copy(source = "https://commons.wikimedia.org.evil.test/wiki/File:Merchant.svg"),
            form.copy(source = "https://commons.wikimedia.org/wiki/File:Merchant.svg?secret=1"),
            form.copy(source = "https://commons.wikimedia.org/wiki/File:"),
            form.copy(license = "Unknown")).forEach { invalid ->
            assertTrue(runCatching { invalid.payload(caps, png) }.isFailure)
        }
        assertNull(LogoSuggestionCapabilities.parse(JSONObject().put("enabled", false)))
        assertTrue(runCatching {
            LogoSuggestionCapabilities.parse(JSONObject("""{"enabled":true,"max_image_bytes":50000,"max_image_dimension":256,"licenses":["CC0-1.0"]}"""))
        }.isFailure)
        assertEquals(caps, LogoSuggestionCapabilities.parse(JSONObject("""{"enabled":true,"max_image_bytes":49152,"max_image_dimension":256,"licenses":["PD-textlogo","CC0-1.0","unknown"]}""")))
    }

    @Test fun exactMetadataFreeRgbaChunksDecodeCorrectly() {
        val pixels = intArrayOf(0xffff0000.toInt(), 0xff00ff00.toInt(), 0xff0000ff.toInt(), -1)
        val bytes = PublicLogoPng.encode(2, 2, pixels)
        val input = DataInputStream(ByteArrayInputStream(bytes))
        assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), ByteArray(8).also { input.readFully(it) })
        fun readChunk(name: String): ByteArray {
            val size = input.readInt()
            val type = ByteArray(4).also { input.readFully(it) }
            assertEquals(name, String(type, Charsets.US_ASCII))
            val data = ByteArray(size).also { input.readFully(it) }
            val crc = CRC32().apply { update(type); update(data) }
            assertEquals(crc.value.toInt(), input.readInt())
            return data
        }
        val header = DataInputStream(ByteArrayInputStream(readChunk("IHDR")))
        assertEquals(2, header.readInt()); assertEquals(2, header.readInt())
        assertArrayEquals(byteArrayOf(8, 6, 0, 0, 0), ByteArray(5).also { header.readFully(it) })
        val rows = InflaterInputStream(ByteArrayInputStream(readChunk("IDAT"))).readBytes()
        assertEquals(18, rows.size)
        assertEquals(1, rows[0].toInt()); assertEquals(1, rows[9].toInt())
        assertEquals(0, readChunk("IEND").size)
        assertEquals(-1, input.read())
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertNotNull(decoded)
        val actual = IntArray(4)
        decoded.getPixels(actual, 0, 2, 0, 0, 2, 2)
        assertArrayEquals(pixels, actual)
    }

    @Test fun noisyImageIsDownscaledUntilItFitsTheServerBudget() {
        val original = Bitmap.createBitmap(420, 300, Bitmap.Config.ARGB_8888)
        val random = Random(5)
        original.setPixels(IntArray(420 * 300) { random.nextInt() or 0xff000000.toInt() }, 0, 420, 0, 0, 420, 300)
        val originalBytes = ByteArrayOutputStream().use { out ->
            original.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
        val normalized = PublicLogoPng.normalize(ByteArrayInputStream(originalBytes), caps)
        assertTrue(normalized.size <= caps.maxImageBytes)
        val decoded = BitmapFactory.decodeByteArray(normalized, 0, normalized.size)
        assertTrue(decoded.width in 1..256 && decoded.height in 1..256)
        assertTrue(decoded.width > decoded.height)
        assertTrue(runCatching { PublicLogoPng.normalize(ByteArrayInputStream(byteArrayOf(1,2,3)), caps) }.isFailure)
    }
}
