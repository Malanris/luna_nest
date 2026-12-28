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

    @Test fun editorSavesOpaqueQrExactlyWithoutAddingASeparateBarcode() {
        val original = SharedLoyaltyCard(name = "Demo", qr = "MEMBERSHIP")
        val card = original.toLoyaltyCard()
        assertFalse(card.hasSeparateBarcode())
        assertEquals("MEMBERSHIP", card.qrValue())
        // A nonfunctional synthetic fixture with a date-like segment.
        val text = "  OFQR.loyalty-demo;20300102030405;not-a-real-code\r\n второй ряд  "
        card.nestQr = text
        val updated = SharedLoyaltyCard.fromEditor(card, original)
        assertTrue(updated.allowed())
        assertEquals(text, SharedLoyaltyCard.read(updated.payload()).qr)
        assertNotNull(updated.matrix(true))
        assertTrue(SharedLoyaltyCard("Demo", number = "0790000000000004").allowed())
        assertFalse(SharedLoyaltyCard("Demo", code = "OFQR.non-qr-field").allowed())
    }

    @Test fun loyaltyNumberWithChecksumSurvivesFamilyEditorAndReopen() {
        // Synthetic loyalty ID, deliberately passes Luhn and starts with a zero.
        val number = "0790000000000004"
        val card = protect.card_locker.LoyaltyCard().apply {
            store = "Loyalty demo"
            cardId = number
            barcodeType = CatimaBarcode.fromBarcode(BarcodeFormat.CODE_128)
            barcodeEncoding = Charsets.UTF_8
            // The editor's “as number” mode leaves the explicit barcode field unset.
            barcodeId = null
        }
        val created = SharedLoyaltyCard.fromEditor(card, null)
        assertTrue(created.allowed())
        assertNotNull(created.matrix(false))
        assertEquals(number, created.number)
        assertEquals(number, created.code)
        assertEquals("", created.qr)
        assertEquals(BarcodeFormat.CODE_128, created.format)

        val reopened = SharedLoyaltyCard.read(created.payload()).toLoyaltyCard()
        assertEquals(number, reopened.cardId)
        assertEquals(number, reopened.barcodeId)
        assertTrue(reopened.hasSeparateBarcode())
        reopened.nestQr = "  loyalty-QR Пример\n  "
        reopened.nestQrFirst = true
        val edited = SharedLoyaltyCard.fromEditor(reopened, created)
        assertTrue(edited.allowed())
        assertEquals(number, edited.number)
        assertEquals(number, edited.code)
        assertEquals(reopened.nestQr, SharedLoyaltyCard.read(edited.payload()).qr)
        assertNotNull(edited.matrix(true))
        assertTrue(edited.qrFirst)
        assertFalse(edited.copy(number = "x".repeat(251)).allowed())
        assertFalse(edited.copy(code = "x".repeat(2001)).allowed())
        assertFalse(edited.copy(format = BarcodeFormat.EAN_13).allowed())
    }

    @Test fun copyingRetainsOpaqueQrAndSeparateBarcodeWhileRejectingOversizePayloads() {
        val local = SharedLoyaltyCard(name = "Demo", code = "LOYALTY-001",
            qr = "1111111111111117", qrFirst = true).toLoyaltyCard()
        val copied = SharedLoyaltyCard.copy(local)
        assertEquals(local.nestQr, copied.qr)
        assertEquals("LOYALTY-001", copied.code)
        assertTrue(copied.qrFirst)
        assertTrue(copied.allowed())

        val whitespace = "  \n  "
        local.nestQr = whitespace
        assertEquals(whitespace, SharedLoyaltyCard.copy(local).qr)
        val oversized = copied.copy(qr = "x".repeat(2954))
        assertFalse(oversized.allowed())
        assertEquals("", SharedLoyaltyCard.read(oversized.payload()).qr)
        local.nestQr = oversized.qr
        assertEquals("", SharedLoyaltyCard.copy(local).qr)
    }

    @Test fun existingFamilyCardCanRestoreOnlyAUniqueMatchingQrWithoutOverwritingBarcode() {
        val existing = SharedLoyaltyCard("Demo", "LOYALTY-001", number = "member-7")
        val match = existing.copy(qr = "  OFQR.demo-not-a-real-code\n ", qrFirst = true)
        val otherCard = match.copy(code = "OTHER")
        assertEquals(match, matchingLocalQr(existing, sequenceOf(match, otherCard)))
        assertNull(matchingLocalQr(existing, sequenceOf(match, match.copy(qr = "DIFFERENT"))))
        assertNull(matchingLocalQr(existing.copy(qr = "KEEP-THIS"), sequenceOf(match)))
    }

    @Test fun restoredCardKeepsBothCodesAfterEncryptedRecordRoundTrip() {
        val source = SharedLoyaltyCard("Demo", "LOYALTY-001",
            qr = "  OFQR.loyalty-demo;20300102030405;fixture\r\n Пример  ", qrFirst = true)
        val key = NestFamilyCipher.generateKey()
        val header = RecordEnvelope("00000000-0000-4000-8000-000000000001", id,
            FamilyRecordKind.CARD, "00000000-0000-4000-8000-000000000002", 2L, false, "")
        val aad = header.aad("00000000-0000-4000-8000-000000000003")
        val wire = NestFamilyCipher.encrypt(key, source.payload().toString().toByteArray(), aad)
        val onOtherDevice = JSONObject(NestFamilyCipher.decrypt(key, wire, aad).toString(Charsets.UTF_8))
        assertEquals(source, SharedLoyaltyCard.read(onOtherDevice))
    }

    @Test fun firstImportKeepsExactQrTextFromActualDatabaseAndSkipsOnlyInvalidQr() {
        val ordinary = "  PERMANENT-QR  "
        val numeric = "1111111111111117"
        val dated = "  OFQR.loyalty-demo;20300102030405;fixture\n второй ряд "
        DBHelper(context).use { db ->
            val sqlite = db.writableDatabase
            fun insert(name: String, qr: String) {
                val row = DBHelper.insertLoyaltyCard(sqlite, context, name, "", null, null,
                    BigDecimal.ZERO, null, "loyalty-member", "LOYALTY-001",
                    CatimaBarcode.fromBarcode(BarcodeFormat.CODE_128), Charsets.UTF_8, null, 0, null, 0)
                DBHelper.setNestCodes(sqlite, row.toInt(), qr, true)
            }
            insert("Ordinary", ordinary)
            insert("Numeric", numeric)
            insert("Date-like", dated)
            insert("Oversize", "x".repeat(2954))
        }
        val preview = readFamilyImport(context)
        val cards = preview.writes.filter { it.kind == FamilyRecordKind.CARD }
            .associate { it.payload.getString("name") to SharedLoyaltyCard.read(it.payload) }
        assertEquals(ordinary, cards.getValue("Ordinary").qr)
        assertEquals("LOYALTY-001", cards.getValue("Ordinary").code)
        assertEquals(numeric, cards.getValue("Numeric").qr)
        assertEquals(dated, cards.getValue("Date-like").qr)
        assertEquals("", cards.getValue("Oversize").qr)
        assertEquals(1, preview.lostQr)
        assertEquals(0, preview.skippedCards)
    }

    @Test fun firstImportPreservesChecksumLoyaltyNumberAndBarcodeFromSQLiteWithOrWithoutQr() {
        val code = "0790000000000004"
        val qr = "  loyalty-QR Пример\r\n  "
        val names = listOf("Loyalty without QR", "Loyalty with QR", "Equal number and QR")
        DBHelper(context).use { db ->
            val sqlite = db.writableDatabase
            fun insert(name: String, barcode: String?, text: String?) {
                val row = DBHelper.insertLoyaltyCard(sqlite, context, name, "", null, null,
                    BigDecimal.ZERO, null, code, barcode,
                    CatimaBarcode.fromBarcode(BarcodeFormat.CODE_128), Charsets.UTF_8, null, 0, null, 0)
                if (text != null) DBHelper.setNestCodes(sqlite, row.toInt(), text, true)
            }
            // Exercise both the "as number" and independent barcode entry modes.
            insert(names[0], null, null)
            insert(names[1], code, qr)
            insert(names[2], code, code)
        }
        val preview = readFamilyImport(context)
        val cards = preview.writes.filter { it.kind == FamilyRecordKind.CARD }
            .associate { it.payload.getString("name") to SharedLoyaltyCard.read(it.payload) }
        assertEquals(3, preview.cards)
        assertEquals(0, preview.skippedCards)
        assertEquals(0, preview.lostQr)
        names.forEachIndexed { index, name ->
            val card = cards.getValue(name)
            assertEquals(code, card.number)
            assertEquals(code, card.code)
            assertEquals(BarcodeFormat.CODE_128, card.format)
            assertEquals("UTF-8", card.encoding)
            assertEquals(listOf("", qr, code)[index], card.qr)
            assertEquals(index != 0, card.qrFirst)
            assertTrue(card.allowed())
        }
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
