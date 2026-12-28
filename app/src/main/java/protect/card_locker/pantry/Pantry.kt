package protect.card_locker.pantry

import org.json.JSONObject
import protect.card_locker.family.isNestUuid
import protect.card_locker.familyrecords.FamilyRecord
import protect.card_locker.familyrecords.FamilyRecordKind
import protect.card_locker.familyrecords.FamilyRecordWrite
import java.math.BigDecimal
import java.util.UUID

internal data class PantryItem(val id: String, val name: String, val unit: String, val minimum: BigDecimal = BigDecimal.ZERO)
internal data class PantryMovement(val id: String, val parent: String, val delta: BigDecimal, val purchase: String? = null)
internal data class PantryStock(val item: PantryItem, val amount: BigDecimal) {
    val low get() = amount <= item.minimum
}
internal data class PantrySnapshot(val items: List<PantryItem>, val movements: List<PantryMovement>) {
    fun stock(): List<PantryStock> {
        val amounts = mutableMapOf<String, BigDecimal>()
        movements.distinctBy { it.id }.forEach { m ->
            amounts[m.parent] = (amounts[m.parent] ?: BigDecimal.ZERO).add(m.delta)
        }
        // Two offline clients can independently create the same pantry item. Retain all
        // IDs/movements, but show one logical stock by normalized product and unit.
        return items.groupBy { pantryIdentity(it.name, it.unit) }.values.map { group ->
            val representative = group.minBy { it.id }
            val total = group.fold(BigDecimal.ZERO) { amount, item -> amount.add(amounts[item.id] ?: BigDecimal.ZERO) }
            PantryStock(representative, total)
        }.sortedWith(compareBy(java.text.Collator.getInstance()) { it.item.name })
    }

    fun containsPurchase(key: String) = movements.any {
        // An older Android client can remove the purchase-cycle field while editing a
        // checked row. In that case do not offer to copy a previously imported line.
        it.purchase == key || (key.endsWith(":legacy") &&
            it.purchase?.startsWith(key.removeSuffix("legacy")) == true)
    }
}

internal fun pantryAmount(input: String): BigDecimal? = input.trim().replace(',', '.')
    .takeIf { it.matches(Regex("[+-]?[0-9]{1,9}(\\.[0-9]{1,3})?")) }
    ?.toBigDecimalOrNull()
    ?.takeIf { it.abs() <= BigDecimal("999999999") }

internal fun BigDecimal.pantryText(): String = stripTrailingZeros().toPlainString()

internal fun pantryMinimum(value: String): BigDecimal? = pantryAmount(value)?.takeIf { it.signum() >= 0 }

internal fun PantryStock.matchesSearch(query: String): Boolean =
    item.name.contains(query.trim(), ignoreCase = true) || item.unit.contains(query.trim(), ignoreCase = true)

internal fun PantrySnapshot.stockSections(query: String): Pair<List<PantryStock>, List<PantryStock>> =
    stock().filter { it.matchesSearch(query) }.partition { it.low }

internal fun pantryIdentity(name: String, unit: String): Pair<String, String> =
    name.trim().lowercase(java.util.Locale.ROOT) to unit.trim().lowercase(java.util.Locale.ROOT)

internal fun PantryItem.toPantryWrite() = FamilyRecordWrite(FamilyRecordKind.PANTRY_ITEM,
    JSONObject().put("name", name).put("unit", unit).put("minimum", minimum.pantryText()), id)
/** A minimum edit is a normal versioned descriptor update, not a balance movement.
 * Keep every existing encrypted field intact and never overwrite a queued descriptor. */
internal fun pantryMinimumWrite(rows: List<FamilyRecord>, id: String, minimum: BigDecimal): FamilyRecordWrite? {
    val checked = pantryMinimum(minimum.pantryText()) ?: return null
    val current = rows.firstOrNull { it.id == id && it.kind == FamilyRecordKind.PANTRY_ITEM && !it.pending } ?: return null
    return FamilyRecordWrite(current.kind, JSONObject(current.payload.toString()).put("minimum", checked.pantryText()),
        current.id, current.version)
}

internal fun PantryMovement.toPantryWrite() = FamilyRecordWrite(FamilyRecordKind.PANTRY_MOVEMENT,
    JSONObject().put("parent_id", parent).put("delta", delta.pantryText()).apply {
        purchase?.let { put("purchase_source", it) }
    }, id)

internal fun pantrySnapshot(rows: List<FamilyRecord>): PantrySnapshot {
    val items = rows.filter { it.kind == FamilyRecordKind.PANTRY_ITEM }.mapNotNull { row ->
        val name = row.payload.optString("name")
        val unit = row.payload.optString("unit")
        if (name.isBlank() || name.length > 120 || unit.isBlank() || unit.length > 24) null else PantryItem(row.id, name, unit, pantryMinimum(row.payload.optString("minimum")) ?: BigDecimal.ZERO)
    }
    val movements = rows.filter { it.kind == FamilyRecordKind.PANTRY_MOVEMENT }.mapNotNull { row ->
        val parent = row.payload.optString("parent_id")
        val delta = pantryAmount(row.payload.optString("delta"))
        if (row.version != 1L || !isNestUuid(parent) || delta == null || delta.signum() == 0) null
        else PantryMovement(row.id, parent, delta, row.payload.optString("purchase_source").takeIf { it.isNotBlank() })
    }
    return PantrySnapshot(items, movements)
}

// Inputs are locally stable opaque purchase/occurrence identifiers, not a product name.
internal fun pantryPurchaseMovementId(source: String): String =
    UUID.nameUUIDFromBytes("luna-nest/pantry/purchase:$source".toByteArray(Charsets.UTF_8)).toString()

internal fun pantryMovement(parent: String, amount: BigDecimal, purchase: String? = null) =
    PantryMovement(purchase?.let(::pantryPurchaseMovementId) ?: UUID.randomUUID().toString(), parent, amount, purchase)
