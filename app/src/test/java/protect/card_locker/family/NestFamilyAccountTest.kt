package protect.card_locker.family

import android.app.Application
import android.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NestFamilyAccountTest {
    private val host = "https://nest.example.org"
    private val family = "c3026f50-8403-483a-86b4-504edd1e0124"
    private val account = "c3026f50-8403-483a-86b4-504edd1e0125"

    @Test
    fun onlyHttpsOriginsWithoutExternalUrlComponents() {
        assertEquals(host, normalizeNestServer(" HTTPS://NEST.EXAMPLE.ORG:443/ "))
        assertEquals("https://nest.example.org:8443", normalizeNestServer("https://nest.example.org:8443/"))
        assertNull(normalizeNestServer("https://nest.example.org:0"))
        listOf("http://nest.example.org", "//nest.example.org", "https://nest.example.org/api",
            "https://evil.example.org@nest.example.org", "https://nest.example.org?q=one",
            "https://nest.example.org#key", "https://nest.example.org\\@evil.example.org",
            "file:///data/luna", "https://nest.example.org%2fevil.example.org",
            "https://nest.example.org:65536").forEach { assertNull(it, normalizeNestServer(it)) }
    }

    @Test
    fun memberAndDeviceCodesRoundTripAndHaveDistinctPurposes() {
        val key = NestFamilyCipher.generateKey()
        val token = "a".repeat(43)
        val invitation = requireNotNull(NestFamilyPrivateCode.parse(NestFamilyPrivateCode(host, family, key, token, null).encode()))
        assertEquals(host, invitation.serverUrl)
        assertEquals(family, invitation.familyId)
        assertEquals(key, invitation.key)
        assertEquals(token, invitation.inviteToken)
        assertNull(invitation.deviceAccountId)
        val backup = requireNotNull(NestFamilyPrivateCode.parse(NestFamilyPrivateCode(host, family, key, null, account).encode()))
        assertEquals(account, backup.deviceAccountId)
        assertNull(backup.inviteToken)
    }

    @Test
    fun rejectsMalformedOrMixedPurposePrivateCodes() {
        val key = NestFamilyCipher.generateKey()
        val token = "b".repeat(43)
        assertNull(NestFamilyPrivateCode.parse(NestFamilyPrivateCode(host, family, key, token, account).encode()))
        assertNull(NestFamilyPrivateCode.parse(NestFamilyPrivateCode(host, family, key, null, null).encode()))
        assertNull(NestFamilyPrivateCode.parse(NestFamilyPrivateCode("http://nest.example.org", family, key, token, null).encode()))
        assertNull(NestFamilyPrivateCode.parse(NestFamilyPrivateCode(host, family, "not-a-key", token, null).encode()))
        assertNull(NestFamilyPrivateCode.parse("LUNANEST1." + "a".repeat(2048)))
        assertNull(NestFamilyPrivateCode.parse("https://example.org/join#private"))
    }

    @Test
    fun inviteQrPayloadBindsSelectedOriginAndFamily() {
        val code = NestFamilyPrivateCode(host, family, NestFamilyCipher.generateKey(), "c".repeat(43), null).encode()
        assertTrue(code.startsWith("LUNANEST1."))
        val bytes = Base64.decode(code.substringAfter('.'), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val envelope = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals(host, envelope.getString("origin"))
        assertEquals(family, envelope.getString("family"))
    }
}
