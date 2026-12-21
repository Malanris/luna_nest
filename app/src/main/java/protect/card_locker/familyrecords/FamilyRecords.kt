package protect.card_locker.familyrecords

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import protect.card_locker.family.isNestUuid

internal enum class FamilyRecordKind(val wire: String) {
    CARD("card"), SHOPPING_LIST("shopping_list"), SHOPPING_ITEM("shopping_item"), EVENT("event"),
    PANTRY_ITEM("pantry_item"), PANTRY_MOVEMENT("pantry_movement");
    val isPantry get() = this == PANTRY_ITEM || this == PANTRY_MOVEMENT
    companion object { fun read(value: String) = entries.single { it.wire == value } }
}

internal data class FamilyRecord(
    val id: String, val kind: FamilyRecordKind, val payload: JSONObject, val version: Long, val pending: Boolean
)

internal data class FamilyRecordWrite(
    val kind: FamilyRecordKind, val payload: JSONObject, val id: String = UUID.randomUUID().toString(),
    val expectedVersion: Long = 0, val deleted: Boolean = false
)

internal data class RecordEnvelope(
    val op: String, val id: String, val kind: FamilyRecordKind, val actor: String,
    val version: Long, val deleted: Boolean, val ciphertext: String, val sequence: Long = 0
) {
    fun aad(family: String): ByteArray = JSONArray().put("luna-nest/family-record/v1")
        .put(family).put(op).put(id).put(kind.wire).put(actor).put(version).put(deleted)
        .toString().toByteArray(Charsets.UTF_8)

    fun encode(): JSONObject = JSONObject().put("op_id", op).put("record_id", id).put("kind", kind.wire)
        .put("base_version", version - 1).put("deleted", deleted).put("ciphertext", ciphertext)

    companion object {
        fun read(j: JSONObject): RecordEnvelope = RecordEnvelope(j.getString("op_id"), j.getString("record_id"),
            FamilyRecordKind.read(j.getString("kind")), j.getString("actor_id"), j.getLong("version"),
            j.getBoolean("deleted"), j.getString("ciphertext"), j.getLong("sequence")).also {
            require(isNestUuid(it.op) && isNestUuid(it.id) && isNestUuid(it.actor) &&
                it.version > 0 && it.sequence > 0 && it.ciphertext.length in 38..87419)
        }
    }
}

internal data class FamilyRecordPage(val records: List<RecordEnvelope>, val cursor: Long, val more: Boolean)

/** An e7 endpoint ignores the optional query and returns its unmarked core stream. */
internal fun readPantryRecordPage(data: JSONObject): FamilyRecordPage? {
    if (data.optString("record_group") != "pantry") return null
    val entries = data.getJSONArray("changes")
    return FamilyRecordPage(List(entries.length()) { RecordEnvelope.read(entries.getJSONObject(it)) },
        data.getLong("cursor"), data.getBoolean("has_more"))
}
