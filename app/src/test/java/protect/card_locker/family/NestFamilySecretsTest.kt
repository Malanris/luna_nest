package protect.card_locker.family

import android.util.Base64
import java.security.GeneralSecurityException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NestFamilySecretsTest {
    private val aad = "luna-nest:test:v1:family:task:op:owner:1".toByteArray(Charsets.UTF_8)
    private val text = "Семейное дело: взять книги 🔒".toByteArray(Charsets.UTF_8)

    @Test
    fun roundTripUsesFreshNonceAndCanonicalEncoding() {
        val key = NestFamilyCipher.generateKey()
        val first = NestFamilyCipher.encrypt(key, text, aad)
        val second = NestFamilyCipher.encrypt(key, text, aad)

        assertEquals(43, key.length)
        assertTrue(NestFamilyCipher.isValidKey(key))
        assertTrue(Regex("[A-Za-z0-9_-]+").matches(first))
        val firstBytes = Base64.decode(first, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val secondBytes = Base64.decode(second, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        assertEquals(12 + text.size + 16, firstBytes.size)
        assertNotEquals(firstBytes.take(12), secondBytes.take(12))
        assertArrayEquals(text, NestFamilyCipher.decrypt(key, first, aad))
        assertArrayEquals(text, NestFamilyCipher.decrypt(key, second, aad))
    }

    @Test
    fun changedEnvelopeMetadataAndUnrelatedKeysCannotOpenContent() {
        val key = NestFamilyCipher.generateKey()
        val wire = NestFamilyCipher.encrypt(key, text, aad)
        val wrongAad = aad.copyOf().apply { set(lastIndex, '2'.code.toByte()) }
        assertThrows(GeneralSecurityException::class.java) {
            NestFamilyCipher.decrypt(key, wire, wrongAad)
        }
        assertThrows(GeneralSecurityException::class.java) {
            NestFamilyCipher.decrypt(NestFamilyCipher.generateKey(), wire, aad)
        }

        val encoded = Base64.decode(wire, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        encoded[encoded.lastIndex] = (encoded.last().toInt() xor 1).toByte()
        val modified = Base64.encodeToString(encoded, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        assertThrows(GeneralSecurityException::class.java) {
            NestFamilyCipher.decrypt(key, modified, aad)
        }
    }

    @Test
    fun malformedKeysAndUnboundedInputsAreRejected() {
        val key = NestFamilyCipher.generateKey()
        assertFalse(NestFamilyCipher.isValidKey(key + "="))
        assertFalse(NestFamilyCipher.isValidKey(key.replaceRange(10, 11, "\n")))
        assertFalse(NestFamilyCipher.isValidKey("A".repeat(42) + "B")) // Non-zero unused bits.
        assertFalse(NestFamilyCipher.isValidKey(key.dropLast(1)))
        assertThrows(IllegalArgumentException::class.java) {
            NestFamilyCipher.encrypt(key, ByteArray(64 * 1024 + 1), aad)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NestFamilyCipher.encrypt(key, text, ByteArray(0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NestFamilyCipher.decrypt(key, "A".repeat(90_000), aad)
        }
    }
}
