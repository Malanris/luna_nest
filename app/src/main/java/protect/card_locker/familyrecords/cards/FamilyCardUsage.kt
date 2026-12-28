package protect.card_locker.familyrecords.cards

import android.content.Context
import android.content.SharedPreferences
import protect.card_locker.DBHelper.LoyaltyCardOrder
import protect.card_locker.DBHelper.LoyaltyCardOrderDirection
import protect.card_locker.familyrecords.FamilyRecord
import protect.card_locker.familytasks.SharedTaskScope
import java.text.Collator

internal data class CardDisplayStats(val count: Long, val lastDisplay: Long)

internal val familySortOptions = listOf(LoyaltyCardOrder.Alpha, LoyaltyCardOrder.MostUsed, LoyaltyCardOrder.LastUsed)

/** Offline and scoped to the current account and family. Never part of a shared record. */
internal class FamilyCardUsage(context: Context, scope: SharedTaskScope) {
    val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences("nest_family_card_usage", Context.MODE_PRIVATE)
    private val prefix = "${scope.server}|${scope.accountId}|${scope.familyId}|"
    private val orderKey = prefix + "sort"
    private val reversedKey = prefix + "reversed"
    private val distanceKey = prefix + "distance_sort"

    fun stats(id: String): CardDisplayStats? {
        val fields = preferences.getString(prefix + id, null)?.split(':', limit = 2) ?: return null
        val count = fields[0].toLongOrNull() ?: return null
        val lastDisplay = fields.getOrNull(1)?.toLongOrNull() ?: return null
        return CardDisplayStats(count, lastDisplay)
    }

    fun record(id: String, displayedAtMillis: Long) {
        val count = stats(id)?.count ?: 0L
        preferences.edit().putString(prefix + id, "${count.coerceAtMost(Long.MAX_VALUE - 1) + 1}:$displayedAtMillis").apply()
    }

    fun getOrder() = familySortOptions.firstOrNull { it.name == preferences.getString(orderKey, null) }
        ?: LoyaltyCardOrder.Alpha

    fun getDirection() = if (preferences.getBoolean(reversedKey, false))
        LoyaltyCardOrderDirection.Descending else LoyaltyCardOrderDirection.Ascending

    fun isDistanceOrder() = preferences.getBoolean(distanceKey, false)

    fun setDistanceOrder() { preferences.edit().putBoolean(distanceKey, true).apply() }

    fun setOrder(order: LoyaltyCardOrder, direction: LoyaltyCardOrderDirection) {
        preferences.edit().putBoolean(distanceKey, false).putString(orderKey, order.name)
            .putBoolean(reversedKey, direction == LoyaltyCardOrderDirection.Descending).apply()
    }

    fun ownsKey(key: String?) = key == null || key.startsWith(prefix)
}

/** Null usage is always after recorded usage, even when reversing. Name and ID break ties. */
internal fun orderFamilyCards(
    rows: List<FamilyRecord>,
    order: LoyaltyCardOrder,
    direction: LoyaltyCardOrderDirection,
    stats: (String) -> CardDisplayStats?,
): List<FamilyRecord> {
    val collator = Collator.getInstance()
    val reversed = direction == LoyaltyCardOrderDirection.Descending
    val usageById = if (order == LoyaltyCardOrder.Alpha) emptyMap() else rows.associate { it.id to stats(it.id) }
    return rows.sortedWith { a, b ->
        fun metrics(id: String): Long? = when (order) {
            LoyaltyCardOrder.LastUsed -> usageById[id]?.lastDisplay
            LoyaltyCardOrder.MostUsed -> usageById[id]?.count
            else -> null
        }
        val av = metrics(a.id)
        val bv = metrics(b.id)
        val an = a.payload.optString("name")
        val bn = b.payload.optString("name")
        val cmp = when {
            order == LoyaltyCardOrder.Alpha -> if (reversed) collator.compare(bn, an) else collator.compare(an, bn)
            av == null -> if (bv == null) 0 else 1
            bv == null -> -1
            reversed -> av.compareTo(bv)
            else -> bv.compareTo(av)
        }
        if (cmp != 0) cmp else collator.compare(an, bn).takeUnless { it == 0 } ?: a.id.compareTo(b.id)
    }
}
