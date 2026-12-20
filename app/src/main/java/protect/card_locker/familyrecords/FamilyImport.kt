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
    val writes: List<FamilyRecordWrite>
)

internal fun readFamilyImport(context: Context): FamilyImport {
    val localCards = DBHelper(context).use { db ->
        DBHelper.getLoyaltyCardCursor(db.readableDatabase, DBHelper.LoyaltyCardArchiveFilter.All).use { c ->
            buildList { while (c.moveToNext()) add(SharedLoyaltyCard.copy(LoyaltyCard.fromCursor(context, c))) }
        }
    }
    val cards = localCards.filter { it.allowed() }
    val shopping = NestShoppingDb.get(context).snapshot()
    val events = NestPlansDb.get(context).events()
    val valid = events.mapNotNull { event -> runCatching { event.details.shareEventPayload() }.getOrNull() }
    val writes = cards.map { FamilyRecordWrite(FamilyRecordKind.CARD, it.payload()) } +
        shopping.lists.flatMap { list ->
            shoppingCopyWrites(list.name, shopping.entries.filter { it.listId == list.id }, bulk = true)
        } + valid.map { FamilyRecordWrite(FamilyRecordKind.EVENT, it) }
    return FamilyImport(cards.size, shopping.lists.size, valid.size, localCards.size - cards.size, events.size - valid.size, writes)
}
