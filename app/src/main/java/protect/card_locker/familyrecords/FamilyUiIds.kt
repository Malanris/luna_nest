package protect.card_locker.familyrecords

import java.util.UUID

/** Stable IDs for legacy UI components; never use these IDs for a server write. */
internal fun familyUiIds(ids: Collection<String>): Map<String, Long> {
    val used = hashSetOf(0L, -1L)
    return ids.distinct().sorted().associateWith { id ->
        val uuid = UUID.fromString(id)
        var candidate = uuid.mostSignificantBits xor uuid.leastSignificantBits
        while (!used.add(candidate)) candidate++
        candidate
    }
}
