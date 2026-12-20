package protect.card_locker.familyrecords

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.zxing.BarcodeFormat
import org.json.JSONObject
import protect.card_locker.family.NestFamilyCipher
import protect.card_locker.DBHelper
import protect.card_locker.CatimaBarcode
import java.math.BigDecimal
import protect.card_locker.familyrecords.cards.matchingLocalQr
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import protect.card_locker.familyrecords.cards.FamilyCardBridge
import protect.card_locker.familyrecords.cards.FamilyCardEditActivity
import protect.card_locker.familyrecords.cards.FamilyCardViewActivity
import protect.card_locker.familyrecords.cards.SharedLoyaltyCard
import protect.card_locker.familytasks.SharedTaskScope

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FamilyCardScreensTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = SharedTaskScope("https://nest.example", "account", "family")
    private val id = "7417031f-e1ad-46c9-b709-b076a075c6bb"

    @Test fun oldPayloadOpensWithBarcodeAndCanAddASeparateQr() {
        val old = SharedLoyaltyCard.read(JSONObject()
            .put("name", "Demo").put("code", "LOYALTY-001").put("format", "CODE_128"))
        val card = old.toLoyaltyCard()
        assertTrue(card.hasSeparateBarcode())
        assertNull(card.qrValue())
        assertFalse(card.nestQrFirst)
        assertEquals("LOYALTY-001", card.barcodeId)
        card.nestQr = "MEMBER-QR"
        card.nestQrFirst = true
        val updated = SharedLoyaltyCard.fromEditor(card, old)
        assertTrue(updated.allowed())
        val reopened = SharedLoyaltyCard.read(updated.payload()).toLoyaltyCard()
        assertTrue(reopened.hasSeparateBarcode())
        assertEquals("LOYALTY-001", reopened.barcodeId)
        assertEquals("MEMBER-QR", reopened.qrValue())
        assertTrue(reopened.nestQrFirst)
    }

    @Test fun editsKeepIndependentCodesAndOriginalFormats() {
        val original = SharedLoyaltyCard("Demo", "9780201379624", BarcodeFormat.EAN_13,
            "carte-é", "ISO-8859-1", false, "ISO-8859-1", "member-7")
        val card = original.toLoyaltyCard()
        card.store = "Renamed"
        assertEquals(original.copy(name = "Renamed"), SharedLoyaltyCard.fromEditor(card, original))
        card.nestQr = "Пример"
        assertEquals("UTF-8", SharedLoyaltyCard.fromEditor(card, original).qrEncoding)
    }

    @Test fun qrOnlyDoesNotBecomeASeparateBarcodeAndPaymentCodesAreRejected() {
        val original = SharedLoyaltyCard(name = "Demo", qr = "MEMBERSHIP")
        val card = original.toLoyaltyCard()
        assertFalse(card.hasSeparateBarcode())
        assertEquals("MEMBERSHIP", card.qrValue())
        assertTrue(original.allowed())
        card.nestQr = "OFQR.demo"
        assertFalse(SharedLoyaltyCard.fromEditor(card, original).allowed())
    }

    @Test fun numericLoyaltyQrIsAvailableOnlyWithExplicitConfirmation() {
        // A synthetic loyalty ID that can be mistaken for a bank number.
        val local = SharedLoyaltyCard(name = "Demo", code = "LOYALTY-001",
            qr = "1111111111111117", qrFirst = true).toLoyaltyCard()
        val normal = SharedLoyaltyCard.copy(local)
        assertEquals("", normal.qr)
        assertEquals("LOYALTY-001", normal.code)
        val confirmed = SharedLoyaltyCard.copy(local, confirmNumericQr = true)
        assertEquals(local.nestQr, confirmed.qr)
        assertTrue(confirmed.qrFirst)
        assertFalse(confirmed.allowed())
        assertTrue(confirmed.allowed(confirmNumericQr = true))
        local.nestQr = "OFQR.example"
        assertEquals("", SharedLoyaltyCard.copy(local, confirmNumericQr = true).qr)
    }

    @Test fun existingFamilyCardCanRestoreOnlyAUniqueMatchingQrWithoutOverwritingBarcode() {
        val existing = SharedLoyaltyCard("Demo", "LOYALTY-001", number = "member-7")
        val match = existing.copy(qr = "PERMANENT-QR", qrFirst = true)
        val otherCard = match.copy(code = "OTHER")
        assertEquals(match, matchingLocalQr(existing, sequenceOf(match, otherCard)))
        assertNull(matchingLocalQr(existing, sequenceOf(match, match.copy(qr = "DIFFERENT"))))
        assertNull(matchingLocalQr(existing.copy(qr = "KEEP-THIS"), sequenceOf(match)))
    }

    @Test fun restoredCardKeepsBothCodesAfterEncryptedRecordRoundTrip() {
        val source = SharedLoyaltyCard("Demo", "LOYALTY-001", qr = "PERMANENT-QR", qrFirst = true)
        val key = NestFamilyCipher.generateKey()
        val header = RecordEnvelope("00000000-0000-4000-8000-000000000001", id,
            FamilyRecordKind.CARD, "00000000-0000-4000-8000-000000000002", 2L, false, "")
        val aad = header.aad("00000000-0000-4000-8000-000000000003")
        val wire = NestFamilyCipher.encrypt(key, source.payload().toString().toByteArray(), aad)
        val onOtherDevice = JSONObject(NestFamilyCipher.decrypt(key, wire, aad).toString(Charsets.UTF_8))
        assertEquals(source, SharedLoyaltyCard.read(onOtherDevice))
    }

    @Test fun firstImportReadsBothActualDatabaseColumnsAndReportsExcludedQr() {
        DBHelper(context).use { db ->
            val sqlite = db.writableDatabase
            fun insert(name: String, qr: String) {
                val row = DBHelper.insertLoyaltyCard(sqlite, context, name, "", null, null,
                    BigDecimal.ZERO, null, "loyalty-member", "LOYALTY-001",
                    CatimaBarcode.fromBarcode(BarcodeFormat.CODE_128), Charsets.UTF_8, null, 0, null, 0)
                DBHelper.setNestCodes(sqlite, row.toInt(), qr, true)
            }
            insert("Ordinary static", "PERMANENT-QR")
            insert("Numeric static", "1111111111111117")
            insert("Changing", "OFQR.example")
        }
        val preview = readFamilyImport(context)
        fun cards(p: FamilyImport) = p.writes.filter { it.kind == FamilyRecordKind.CARD }
            .associate { it.payload.getString("name") to SharedLoyaltyCard.read(it.payload) }
        val initial = cards(preview)
        assertEquals("PERMANENT-QR", initial.getValue("Ordinary static").qr)
        assertEquals("LOYALTY-001", initial.getValue("Ordinary static").code)
        assertEquals("", initial.getValue("Numeric static").qr)
        assertEquals("", initial.getValue("Changing").qr)
        assertEquals(2, preview.lostQr)
        assertEquals(1, preview.numericQrs)
        val accepted = preview.withNumericQr()
        assertEquals("1111111111111117", cards(accepted).getValue("Numeric static").qr)
        assertEquals("", cards(accepted).getValue("Changing").qr)
        assertEquals(1, accepted.lostQr)
    }

    @Test fun familyEntryPointsAreExplicitPrivateAndDoNotIncludePayload() {
        val view = FamilyCardBridge.viewIntent(context, scope, id)
        val add = FamilyCardBridge.addIntent(context, scope)
        assertEquals(FamilyCardViewActivity::class.java.name, view.component?.className)
        assertEquals(FamilyCardEditActivity::class.java.name, add.component?.className)
        for (intent in listOf(view, add)) {
            @Suppress("DEPRECATION")
            val registered = context.packageManager.getActivityInfo(intent.component!!, 0)
            assertFalse(registered.exported)
            assertNull(intent.data)
            assertTrue(intent.extras!!.keySet().all { it in setOf("nest.family.card.id",
                "nest.family.card.server", "nest.family.card.account", "nest.family.card.family",
                "nest.family.card.version") })
        }
    }
}
