package protect.card_locker.family

import android.app.Application
import android.util.Base64
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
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
    @Test
    fun qrDisplayedOnFamilyScreenDecodesToJoinCodeWithoutEmail() {
        val token = "z".repeat(43)
        val key = NestFamilyCipher.generateKey()
        val code = NestFamilyPrivateCode(host, family, key, token, null).encode()
        val size = 440
        val matrix = familyPrivateCodeMatrix(code, size)
        val pixels = IntArray(size * size) { n -> if (matrix.get(n % size, n / size)) 0 else 0xffffff }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, pixels)))
        val scanned = QRCodeReader().decode(bitmap, mapOf(DecodeHintType.PURE_BARCODE to true)).text
        assertEquals(code, scanned)
        val invite = requireNotNull(NestFamilyPrivateCode.parse(scanned))
        assertEquals(token, invite.inviteToken)
        assertEquals(key, invite.key)
        assertEquals(host, invite.serverUrl)
        assertNull(invite.deviceAccountId)
    }

    @Test
    fun inviteClipboardAndScannerUseTheSameCode() {
        val key = NestFamilyCipher.generateKey()
        val token = "q".repeat(43)
        val code = NestFamilyPrivateCode(host, family, key, token, null).encode()
        val clip = privateInvitationClip(code)
        assertEquals(code, clip.getItemAt(0).text.toString())
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            assertTrue(clip.description.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
        }
        val scanned = requireNotNull(privateCodeFromScan(code))
        assertEquals(code, scanned)
        assertEquals(token, NestFamilyPrivateCode.parse(scanned)!!.inviteToken)
        assertNull(privateCodeFromScan(null))
        assertNull(privateCodeFromScan("  "))
        val tooLong = privateCodeFromScan("LUNANEST1." + "a".repeat(3000))!!
        assertEquals(2049, tooLong.length)
        assertNull(NestFamilyPrivateCode.parse(tooLong))
    }


    @Test
    fun memberCapacityParsesNewAndOldBackendWithoutInventingSlots() {
        val members = org.json.JSONArray().put(JSONObject().put("id", account).put("role", "admin")
            .put("display_name", "Creator"))
        val reply = JSONObject().put("members", members)
        assertNull(readNestFamilyMembership(reply).capacity)
        val cap = JSONObject().put("used", 1).put("limit", 5).put("remaining", 4).put("can_manage", true)
        reply.put("capacity", cap)
        assertEquals(NestFamilyCapacity(1, 5, 4, true), readNestFamilyMembership(reply).capacity)
        cap.put("can_change_limit", true)
        assertEquals(NestFamilyCapacity(1, 5, 4, true, true), readNestFamilyMembership(reply).capacity)
        cap.put("can_change_limit", false)
        cap.put("limit", JSONObject.NULL).put("remaining", JSONObject.NULL).put("can_manage", false)
        assertEquals(NestFamilyCapacity(1, null, null, false), readNestFamilyMembership(reply).capacity)
        cap.put("limit", 1).put("remaining", 0)
        assertEquals(0, readNestFamilyMembership(reply).capacity?.remaining)
        cap.put("remaining", 10)
        assertTrue(runCatching { readNestFamilyMembership(reply) }.isFailure)
    }

    @Test
    fun profileAndMemberNamesRemainCompatibleWithLegacyResponses() {
        val me = JSONObject().put("id", account).put("email", "me@example.net")
        assertEquals(NestFamilyIdentity(account, "me@example.net"), readNestFamilyIdentity(me))
        me.put("can_edit_name", true).put("display_name", "Настоящее имя")
        assertEquals(NestFamilyIdentity(account, "me@example.net", "Настоящее имя", true), readNestFamilyIdentity(me))
        val member = JSONObject().put("id", account).put("role", "editor").put("display_name", "Семейное имя")
            .put("account_email", "member@example.net")
        val cap = JSONObject().put("used", 1).put("limit", 5).put("remaining", 4).put("can_manage", true)
        val reply = JSONObject().put("members", org.json.JSONArray().put(member)).put("capacity", cap)
        assertNull(readNestFamilyMembership(reply).members.single().accountEmail)
        cap.put("can_rename_members", true)
        assertTrue(readNestFamilyMembership(reply).capacity!!.canRenameMembers)
        assertEquals("member@example.net", readNestFamilyMembership(reply).members.single().accountEmail)
        cap.put("can_manage", false).put("can_rename_members", false)
        assertNull(readNestFamilyMembership(reply).members.single().accountEmail)
        member.put("account_email", JSONObject.NULL)
        assertNull(readNestFamilyMembership(reply).members.single().accountEmail)
    }
}
