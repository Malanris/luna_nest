package protect.card_locker.familyrecords

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.zxing.BarcodeFormat
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import protect.card_locker.NestSection
import protect.card_locker.familySyncGroup
import protect.card_locker.family.NestFamilyCipher
import protect.card_locker.familyrecords.calendar.parseSharedEvent
import protect.card_locker.familyrecords.calendar.shareEventPayload
import protect.card_locker.familyrecords.cards.SharedLoyaltyCard
import protect.card_locker.familyrecords.shopping.shoppingCopyWrites
import protect.card_locker.familytasks.SharedTaskScope
import protect.card_locker.plans.PlanDetails
import protect.card_locker.shopping.ShoppingEntry
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FamilyRecordsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = SharedTaskScope("https://nest.example", "account", "family")
    private val original = RecordEnvelope("op-1","record",FamilyRecordKind.EVENT,"author",1,false,"protected")

    @Test fun regularBottomTabsReuseTheSameFamilyRecordSyncScope() {
        val records = familySyncGroup(NestSection.CARDS)
        assertEquals(records, familySyncGroup(NestSection.SHOPPING))
        assertEquals(records, familySyncGroup(NestSection.PLANS))
        assertNotEquals(records, familySyncGroup(NestSection.TASKS))
        assertNotEquals(records, familySyncGroup(NestSection.HOME))
    }

    @Test fun quietPollingOnlyPublishesActualChanges() {
        val id = "735e1b31-1fd8-4c91-a585-b19801d8d7ab"
        val base = FamilyRecord(id, FamilyRecordKind.CARD, JSONObject().put("name", "Demo"), 1L, false)
        val state = FamilyRecordsState(scope = scope, records = listOf(base))
        assertTrue(stableFamilyProjection(state, state.copy(records = listOf(base.copy(payload =
            JSONObject().put("name", "Demo"))))))
        assertFalse(stableFamilyProjection(state, state.copy(records = listOf(base.copy(payload =
            JSONObject().put("name", "Changed"))))))
        assertFalse(stableFamilyProjection(state, state.copy(offline = true)))
        assertFalse(stableFamilyProjection(state, state.copy(scope = scope.copy(accountId = "other"))))
    }

    @Test fun localUiIdsStayStableAcrossRecordOrderAndAvoidCollisions() {
        val a = "00000000-0000-0000-0000-000000000000"
        val b = "00000000-0000-0001-0000-000000000001"
        val c = "00000000-0000-0001-0000-000000000002"
        val ids = familyUiIds(listOf(a, b, c))
        assertEquals(ids, familyUiIds(listOf(c, b, a)))
        assertEquals(3, ids.values.toSet().size)
        assertFalse(ids.values.any { it == 0L || it == -1L })
    }

    @Test fun offlineOutboxIsAtomicAndRestrictedByAccountAndFamily() {
        val file = "test-family-records-outbox"
        context.deleteDatabase(file)
        FamilyRecordStore(context, file).use { db ->
            val other = original.copy(op = "op-2", id = "second")
            assertThrows(android.database.SQLException::class.java) { db.enqueue(scope, listOf(original, other, other)) }
            assertTrue(db.projection(scope).queue.isEmpty())
            db.enqueue(scope, listOf(original, other))
        }
        FamilyRecordStore(context, file).use { db ->
            assertEquals(2, db.projection(scope).queue.size)
            assertTrue(db.projection(scope.copy(accountId = "other")).queue.isEmpty())
            assertTrue(db.projection(scope.copy(familyId = "other")).queue.isEmpty())
            db.flag(scope, "op-1")
            assertTrue(db.projection(scope).queue.first().blocked)
            db.discard(scope, "op-1")
            assertEquals(1, db.projection(scope).queue.size)
        }
    }

    @Test fun enablingWholeFamilyIsAtomicAndSafeToRepeat() {
        val file = "test-family-records-activation"
        context.deleteDatabase(file)
        val unique = original.copy(op = "op-2", id = "second")
        FamilyRecordStore(context, file).use { db ->
            assertFalse(db.activated(scope))
            assertThrows(android.database.SQLException::class.java) {
                db.activate(scope, listOf(original, unique, unique))
            }
            assertFalse(db.activated(scope))
            assertTrue(db.projection(scope).queue.isEmpty())
            db.activate(scope, listOf(original, unique))
        }
        FamilyRecordStore(context, file).use { db ->
            assertTrue(db.activated(scope))
            assertFalse(db.activated(scope.copy(accountId = "other")))
            db.activate(scope, listOf(original.copy(op = "op-3", id = "third")))
            assertEquals(2, db.projection(scope).queue.size)
        }
    }

    @Test fun repeatedPageDoesNotOverwriteNewerAcknowledgmentOrUndoDeletion() {
        val file = "test-family-records-cursor"
        context.deleteDatabase(file)
        FamilyRecordStore(context, file).use { db ->
            val a = original.copy(sequence = 1)
            val b = a.copy(op = "op-2", version = 2, sequence = 4, deleted = true)
            db.applyPage(scope, listOf(a), 1)
            db.acknowledge(scope, b)
            db.applyPage(scope, listOf(a, b), 4)
            assertEquals(listOf(b), db.projection(scope).snapshots)
            assertEquals(4L, db.cursor(scope))
            assertThrows(IllegalStateException::class.java) {
                db.applyPage(scope, listOf(b.copy(op = "op-3", version = 3, sequence = 5, deleted = false)), 5)
            }
            assertEquals(4L, db.cursor(scope))
        }
    }

    @Test fun oldServerCoreResponseCannotBeTakenForPantryCapability() {
        val old = JSONObject().put("changes", org.json.JSONArray().put("not a pantry envelope"))
            .put("cursor", 46).put("has_more", true)
        assertNull(readPantryRecordPage(old))
        val pantry = JSONObject().put("record_group", "pantry").put("changes", org.json.JSONArray())
            .put("cursor", 0).put("has_more", false)
        val decoded = requireNotNull(readPantryRecordPage(pantry))
        assertEquals(0L, decoded.cursor)
        assertTrue(decoded.records.isEmpty())
    }

    @Test fun pantryCursorDoesNotAdvanceTheV1CoreCursor() {
        val file = "test-family-pantry-cursor"
        context.deleteDatabase(file)
        FamilyRecordStore(context, file).use { db ->
            db.applyPage(scope, listOf(original.copy(sequence = 46)), 46)
            assertFalse(db.pantryAvailable(scope))
            assertEquals(0L, db.cursor(scope, pantry = true))
            val move = original.copy(kind = FamilyRecordKind.PANTRY_MOVEMENT, id = "movement", sequence = 2)
            db.applyPage(scope, listOf(move), 2, pantry = true)
            assertTrue(db.pantryAvailable(scope))
            assertFalse(db.pantryAvailable(scope.copy(accountId = "other")))
            assertEquals(46L, db.cursor(scope))
            assertEquals(2L, db.cursor(scope, pantry = true))
            assertThrows(IllegalArgumentException::class.java) {
                db.applyPage(scope, listOf(move.copy(sequence = 47)), 47)
            }
        }
        FamilyRecordStore(context, file).use { db ->
            assertEquals(setOf(FamilyRecordKind.EVENT, FamilyRecordKind.PANTRY_MOVEMENT),
                db.projection(scope).snapshots.map { it.kind }.toSet())
        }
    }

    @Test fun standardEnvelopeValidatesFamilyKindAndActor() {
        val key = NestFamilyCipher.generateKey()
        val body = """{"name":"Private test value"}""".toByteArray()
        val wire = NestFamilyCipher.encrypt(key, body, original.aad(scope.familyId))
        assertArrayEquals(body, NestFamilyCipher.decrypt(key, wire, original.aad(scope.familyId)))
        for (different in listOf(original.copy(actor = "different"), original.copy(kind = FamilyRecordKind.CARD))) {
            assertTrue(runCatching { NestFamilyCipher.decrypt(key, wire, different.aad(scope.familyId)) }.isFailure)
        }
        assertTrue(runCatching { NestFamilyCipher.decrypt(key, wire, original.aad("other family")) }.isFailure)
    }

    @Test fun codesAndShoppingAndEventsRoundTripWithoutPrivateFields() {
        val card = SharedLoyaltyCard("Test shop", "123456", BarcodeFormat.CODE_128, "Карта 123456", qrFirst = true)
        assertTrue(card.allowed())
        assertEquals(card, SharedLoyaltyCard.read(card.payload()))
        assertNotNull(card.matrix(false))
        assertNotNull(card.matrix(true))
        assertFalse(SharedLoyaltyCard("Test", qr = "ofqr.synthetic-expiring-example").allowed())
        val source = ShoppingEntry(1, 2, "Milk", "2", "Dairy", true)
        val writes = shoppingCopyWrites("Food", listOf(source))
        assertEquals(2, writes.size)
        assertEquals(writes[0].id, writes[1].payload.getString("list"))
        assertTrue(writes[1].payload.getBoolean("bought"))
        assertFalse(writes[1].payload.has("local_id"))
        val event = PlanDetails("Dinner", LocalDate.of(2028, 2, 29), 960, 1020, "Home", "Invite family")
        assertEquals(event, parseSharedEvent(event.shareEventPayload()))
        assertFalse(event.shareEventPayload().has("reminder"))
        assertNull(parseSharedEvent(event.shareEventPayload().put("end_minute", 959)))
    }
}
