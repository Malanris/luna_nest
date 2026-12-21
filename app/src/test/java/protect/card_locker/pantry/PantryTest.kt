package protect.card_locker.pantry

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import protect.card_locker.family.NestFamilyCipher
import protect.card_locker.familyrecords.FamilyRecord
import protect.card_locker.familyrecords.FamilyRecordKind
import protect.card_locker.familyrecords.RecordEnvelope
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PantryTest {
    @Test fun exactDecimalAndOfflineEditsCommuteWithoutClamping() {
        val item = PantryItem(UUID.randomUUID().toString(), "Milk", "l")
        val starting = pantryMovement(item.id, requireNotNull(pantryAmount("1,2")))
        val phoneA = pantryMovement(item.id, requireNotNull(pantryAmount("-1.0")))
        val phoneB = pantryMovement(item.id, requireNotNull(pantryAmount("-0,5")))
        val snapshot = PantrySnapshot(listOf(item), listOf(starting, phoneA, phoneB, phoneA))
        assertEquals("-0.3", snapshot.stock().single().amount.pantryText())
        assertEquals(snapshot.stock(), snapshot.copy(movements = snapshot.movements.reversed()).stock())
        assertNull(pantryAmount("NaN"))
        assertNull(pantryAmount("1e3"))
        assertNull(pantryAmount("1.2345"))
    }

    @Test fun independentlyCreatedProductsWithTheSameUnitDisplayOneBalance() {
        val a = PantryItem(UUID.randomUUID().toString(), "Milk", "l")
        val b = PantryItem(UUID.randomUUID().toString(), " milk ", "L")
        val otherUnit = PantryItem(UUID.randomUUID().toString(), "Milk", "bottles")
        val stock = PantrySnapshot(listOf(a, b, otherUnit), listOf(
            pantryMovement(a.id, requireNotNull(pantryAmount("1.2"))),
            pantryMovement(b.id, requireNotNull(pantryAmount("0.3")))
        )).stock()
        assertEquals(2, stock.size)
        assertEquals("1.5", stock.first { it.item.id != otherUnit.id }.amount.pantryText())
    }

    @Test fun rejectsInvalidAndUpdatedRemoteMovements() {
        val item = PantryItem(UUID.randomUUID().toString(), "Milk", "l")
        val a = pantryMovement(item.id, requireNotNull(pantryAmount("2")))
        val b = pantryMovement(item.id, requireNotNull(pantryAmount("3")))
        val rows = listOf(
            FamilyRecord(item.id, FamilyRecordKind.PANTRY_ITEM, item.toPantryWrite().payload, 1, false),
            FamilyRecord(a.id, FamilyRecordKind.PANTRY_MOVEMENT, a.toPantryWrite().payload, 1, false),
            FamilyRecord(b.id, FamilyRecordKind.PANTRY_MOVEMENT, b.toPantryWrite().payload, 2, false),
            FamilyRecord(UUID.randomUUID().toString(), FamilyRecordKind.PANTRY_MOVEMENT,
                JSONObject().put("parent_id", "not-a-uuid").put("delta", "20"), 1, false)
        )
        assertEquals("2", pantrySnapshot(rows).stock().single().amount.pantryText())
    }

    @Test fun duplicatePurchaseIsAtomicAndSurvivesReopening() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "test-pantry-atomic.db"
        context.deleteDatabase(name)
        val milk = PantryItem(UUID.randomUUID().toString(), "Milk", "l")
        val duplicate = PantryItem(UUID.randomUUID().toString(), "Milk", "l")
        val source = "local:5:test-cycle"
        val qty = requireNotNull(pantryAmount("2.5"))
        PantryDb(context, name).use { it.save(milk, pantryMovement(milk.id, qty, source)) }
        PantryDb(context, name).use { db ->
            val same = pantryMovement(duplicate.id, qty, source)
            assertEquals(pantryPurchaseMovementId(source), same.id)
            assertThrows(android.database.SQLException::class.java) { db.save(duplicate, same) }
            val snapshot = db.snapshot()
            assertTrue(snapshot.containsPurchase(source))
            assertEquals("2.5", snapshot.stock().single().amount.pantryText())
            db.save(null, pantryMovement(milk.id, qty, "local:5:next-cycle"))
            assertEquals("5", db.snapshot().stock().single().amount.pantryText())
        }
    }

    @Test fun pantryParentAmountAndSourceAreInEncryptedPayloadOnly() {
        val family = UUID.randomUUID().toString()
        val key = NestFamilyCipher.generateKey()
        val parent = UUID.randomUUID().toString()
        val movement = pantryMovement(parent, requireNotNull(pantryAmount("12.125")), "private-purchase-source")
        val write = movement.toPantryWrite()
        val e = RecordEnvelope(UUID.randomUUID().toString(), movement.id, write.kind,
            UUID.randomUUID().toString(), 1, false, "")
        val payload = write.payload.toString().toByteArray()
        val sealed = e.copy(ciphertext = NestFamilyCipher.encrypt(key, payload, e.aad(family)))
        val wire = sealed.encode().toString()
        assertFalse(wire.contains(parent))
        assertFalse(wire.contains("12.125"))
        assertFalse(wire.contains("private-purchase-source"))
        assertEquals(0, sealed.encode().getInt("base_version"))
        assertArrayEquals(payload, NestFamilyCipher.decrypt(key, sealed.ciphertext, sealed.aad(family)))
    }
}
