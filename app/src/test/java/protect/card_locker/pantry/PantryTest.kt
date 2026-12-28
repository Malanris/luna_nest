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

    @Test fun minimumDefaultsToZeroAndMigratesV1WithoutChangingStock() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "test-pantry-v1-migrate.db"
        context.deleteDatabase(name)
        val id = UUID.randomUUID().toString()
        val movementId = UUID.randomUUID().toString()
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
            old.execSQL("CREATE TABLE pantry_items (id TEXT PRIMARY KEY NOT NULL,name TEXT NOT NULL,unit TEXT NOT NULL)")
            old.execSQL("CREATE TABLE pantry_movements (id TEXT PRIMARY KEY NOT NULL,parent TEXT NOT NULL REFERENCES pantry_items(id), delta TEXT NOT NULL,purchase TEXT UNIQUE)")
            old.execSQL("INSERT INTO pantry_items VALUES (?,?,?)", arrayOf(id, "Milk", "l"))
            old.execSQL("INSERT INTO pantry_movements VALUES (?,?,?,?)", arrayOf(movementId, id, "1.25", "local:5:old-cycle"))
            old.version = 1
        }
        PantryDb(context, name).use { db ->
            val stock = db.snapshot().stock().single()
            assertEquals("0", stock.item.minimum.pantryText())
            assertFalse(stock.low)
            assertEquals("1.25", stock.amount.pantryText())
            db.setMinimum(id, requireNotNull(pantryMinimum("1,5")))
        }
        PantryDb(context, name).use { db ->
            val snapshot = db.snapshot()
            assertEquals("1.5", snapshot.stock().single().item.minimum.pantryText())
            assertTrue(snapshot.stock().single().low)
            assertEquals("1.25", snapshot.stock().single().amount.pantryText())
            assertTrue(snapshot.containsPurchase("local:5:old-cycle"))
            assertEquals(movementId, snapshot.movements.single().id)
        }
    }

    @Test fun searchAndThresholdPartitionIncludesEqualityAndOutOfStock() {
        val a = PantryItem(UUID.randomUUID().toString(), "Milk", "l", requireNotNull(pantryMinimum("1.25")))
        val b = PantryItem(UUID.randomUUID().toString(), "Bread", "pcs")
        val c = PantryItem(UUID.randomUUID().toString(), "Tea", "g")
        val s = PantrySnapshot(listOf(a,b,c), listOf(
            pantryMovement(a.id, requireNotNull(pantryAmount("1.25"))),
            pantryMovement(c.id, requireNotNull(pantryAmount("20")))
        ))
        assertEquals(setOf(a.id,b.id), s.stockSections("").first.map { it.item.id }.toSet())
        assertEquals(listOf(c.id), s.stockSections("").second.map { it.item.id })
        assertEquals(listOf(a.id), s.stockSections(" miL ").first.map { it.item.id })
        assertTrue(s.stockSections("missing").first.isEmpty())
        assertTrue(s.stockSections("missing").second.isEmpty())
        assertNull(pantryMinimum("-1"))
        assertNull(pantryMinimum("1e3"))
    }

    @Test fun familyMinimumEditUsesRevisionPreservesPayloadAndRejectsPending() {
        val item = PantryItem(UUID.randomUUID().toString(), "Milk", "l")
        val old = FamilyRecord(item.id, FamilyRecordKind.PANTRY_ITEM,
            JSONObject().put("name", item.name).put("unit", item.unit).put("future", "preserve"), 4, false)
        val original = pantrySnapshot(listOf(old)).items.single()
        assertEquals("0", original.minimum.pantryText())
        val update = requireNotNull(pantryMinimumWrite(listOf(old), item.id, requireNotNull(pantryMinimum("1.75"))))
        assertEquals(4L, update.expectedVersion)
        assertEquals("preserve", update.payload.getString("future"))
        assertEquals("1.75", update.payload.getString("minimum"))
        assertFalse(old.payload.has("minimum"))
        assertEquals("1.75", pantrySnapshot(listOf(old.copy(payload = update.payload, version = 5))).items.single().minimum.pantryText())
        assertNull(pantryMinimumWrite(listOf(old.copy(pending = true)), item.id, requireNotNull(pantryMinimum("2"))))
        val family = UUID.randomUUID().toString()
        val secret = NestFamilyCipher.generateKey()
        val header = RecordEnvelope(UUID.randomUUID().toString(), item.id, update.kind, UUID.randomUUID().toString(), 5, false, "")
        val plain = update.payload.toString().toByteArray()
        val sealed = header.copy(ciphertext = NestFamilyCipher.encrypt(secret, plain, header.aad(family)))
        assertFalse(sealed.encode().has("minimum"))
        assertEquals(4L, sealed.encode().getLong("base_version"))
        assertArrayEquals(plain, NestFamilyCipher.decrypt(secret, sealed.ciphertext, sealed.aad(family)))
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
