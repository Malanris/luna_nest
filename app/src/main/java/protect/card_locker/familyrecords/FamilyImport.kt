package protect.card_locker.familyrecords

import android.content.Context
import protect.card_locker.DBHelper
import protect.card_locker.LoyaltyCard
import protect.card_locker.familyrecords.calendar.shareEventPayload
import protect.card_locker.familyrecords.cards.SharedLoyaltyCard
import protect.card_locker.familyrecords.shopping.shoppingCopyWrites
import protect.card_locker.plans.NestPlansDb
import protect.card_locker.shopping.NestShoppingDb

internal data class FamilyImport(
    val cards: Int, val lists: Int, val events: Int, val skippedCards: Int, val skippedEvents: Int,
    val writes: List<FamilyRecordWrite>, val lostQr: Int, val numericQrs: Int,
    private val numericCardWrites: List<FamilyRecordWrite>, private val recoveredPartialQr: Int
) {
    fun withNumericQr(): FamilyImport = copy(
        cards = numericCardWrites.size,
        skippedCards = skippedCards - (numericCardWrites.size - cards),
        lostQr = (lostQr - recoveredPartialQr).coerceAtLeast(0),
        writes = numericCardWrites + writes.filter { it.kind != FamilyRecordKind.CARD }
    )
}

internal fun readFamilyImport(context: Context): FamilyImport {
    val localCards = DBHelper(context).use { db ->
        DBHelper.getLoyaltyCardCursor(db.readableDatabase, DBHelper.LoyaltyCardArchiveFilter.All).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val card = LoyaltyCard.fromCursor(context, c)
                    add(Triple(SharedLoyaltyCard.copy(card),
                        SharedLoyaltyCard.copy(card, confirmNumericQr = true), card.qrValue() != null))
                }
            }
        }
    }
    val indexed = localCards.map { java.util.UUID.randomUUID().toString() to it }
    val cards = indexed.mapNotNull { (id, pair) ->
        pair.first.takeIf { it.allowed() }?.let { FamilyRecordWrite(FamilyRecordKind.CARD, it.payload(), id) }
    }
    val numericCards = indexed.mapNotNull { (id, pair) ->
        pair.second.takeIf { it.allowed(confirmNumericQr = true) }
            ?.let { FamilyRecordWrite(FamilyRecordKind.CARD, it.payload(), id) }
            ?: pair.first.takeIf { it.allowed() }?.let { FamilyRecordWrite(FamilyRecordKind.CARD, it.payload(), id) }
    }
    val missingQr = localCards.count { (ordinary, _, originalHasQr) ->
        originalHasQr && ordinary.allowed() && ordinary.qr.isBlank()
    }
    val numericQrs = localCards.count { (ordinary, optIn, _) ->
        ordinary.qr.isBlank() && optIn.qr.isNotBlank() && optIn.allowed(confirmNumericQr = true)
    }
    val shopping = NestShoppingDb.get(context).snapshot()
    val events = NestPlansDb.get(context).events()
    val valid = events.mapNotNull { event -> runCatching { event.details.shareEventPayload() }.getOrNull() }
    val writes = cards +
        shopping.lists.flatMap { list ->
            shoppingCopyWrites(list.name, shopping.entries.filter { it.listId == list.id }, bulk = true)
        } + valid.map { FamilyRecordWrite(FamilyRecordKind.EVENT, it) }
    return FamilyImport(cards.size, shopping.lists.size, valid.size, localCards.size - cards.size, events.size - valid.size, writes, missingQr, numericQrs, numericCards, localCards.count { (base, optIn, _) ->
        base.qr.isBlank() && base.allowed() && optIn.qr.isNotBlank() && optIn.allowed(confirmNumericQr = true)
    })
}
