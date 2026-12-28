package protect.card_locker.family

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import protect.card_locker.familyrecords.RecordEnvelope
import protect.card_locker.familyrecords.FamilyRecordPage
import protect.card_locker.familyrecords.readPantryRecordPage

internal fun normalizeNestServer(value: String): String? {
    val parsed = try { URI(value.trim()) } catch (_: Exception) { return null }
    val host = parsed.host?.lowercase(Locale.ROOT) ?: return null
    if (!parsed.scheme.equals("https", ignoreCase = true) || parsed.rawUserInfo != null ||
        parsed.rawQuery != null || parsed.rawFragment != null || parsed.rawPath !in setOf("", "/") ||
        parsed.port !in -1..65535 || parsed.port == 0 || host.endsWith(".")) return null
    val port = if (parsed.port == 443) -1 else parsed.port
    return try { URI("https", null, host, port, null, null, null).toASCIIString() } catch (_: Exception) { null }
}

internal fun isNestUuid(value: String): Boolean =
    runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

internal data class NestFamilyIdentity(
    val id: String, val email: String, val displayName: String? = null, val canEditName: Boolean = false,
)
internal data class NestFamilyRecord(val id: String, val name: String, val role: String)
internal data class NestFamilyMember(
    val id: String, val role: String, val displayName: String, val accountEmail: String? = null,
)

internal data class NestFamilyCapacity(
    val used: Int, val limit: Int?, val remaining: Int?, val canManage: Boolean,
    val canChangeLimit: Boolean = false,
    val canRenameMembers: Boolean = false,
)
internal data class NestFamilyMembership(val members: List<NestFamilyMember>, val capacity: NestFamilyCapacity?)

internal fun readNestFamilyMembership(json: JSONObject): NestFamilyMembership {
    val creatorCanRename = json.optJSONObject("capacity")?.let {
        it.optBoolean("can_manage") && it.optBoolean("can_rename_members")
    } == true
    val members = json.getJSONArray("members").objects {
        NestFamilyMember(it.uuid("id"), it.getString("role"), it.optString("display_name", ""),
            if (creatorCanRename && !it.isNull("account_email")) it.getString("account_email") else null)
    }
    val capacity = json.optJSONObject("capacity")?.let {
        val used = it.getInt("used")
        val limit = if (it.isNull("limit")) null else it.getInt("limit")
        val remaining = if (it.isNull("remaining")) null else it.getInt("remaining")
        require(used == members.size && (limit == null || limit > 0) &&
            remaining == limit?.let { maxOf(0, it - used) })
        val canManage = it.getBoolean("can_manage")
        val canChangeLimit = it.optBoolean("can_change_limit", false)
        val canRenameMembers = it.optBoolean("can_rename_members", false)
        require((!canChangeLimit && !canRenameMembers) || canManage)
        NestFamilyCapacity(used, limit, remaining, canManage, canChangeLimit, canRenameMembers)
    }
    return NestFamilyMembership(members, capacity)
}


internal fun readNestFamilyIdentity(json: JSONObject): NestFamilyIdentity =
    NestFamilyIdentity(json.uuid("id"), json.getString("email"),
        if (json.isNull("display_name")) null else json.getString("display_name").takeIf { it.isNotBlank() },
        json.optBoolean("can_edit_name", false))

internal class NestFamilyTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long,
)

internal data class NestFamilyOperation(
    val opId: String,
    val taskId: String,
    val ownerId: String,
    val assigneeId: String?,
    val status: String,
    val deleted: Boolean,
    val ciphertext: String,
    val baseVersion: Long,
)

internal data class NestFamilyChange(
    val seq: Long,
    val opId: String,
    val taskId: String,
    val ownerId: String,
    val assigneeId: String?,
    val status: String,
    val deleted: Boolean,
    val ciphertext: String,
    val version: Long,
)

internal data class NestFamilyChanges(val changes: List<NestFamilyChange>, val cursor: Long, val hasMore: Boolean)
internal class NestFamilyApiException(val status: Int, val detail: String? = null) : IOException("Nest request failed (HTTP $status)")

internal class NestFamilyApi(baseUrl: String) {
    val baseUrl = requireNotNull(normalizeNestServer(baseUrl)) { "An HTTPS server origin is required" }

    fun requestCode(email: String, displayName: String? = null) {
        val body = JSONObject().put("email", email).put("create_user", true)
        if (displayName != null) body.put("data", JSONObject().put("display_name", displayName))
        request("POST", "/auth/v1/otp", body = body)
    }

    fun verify(email: String, code: String): NestFamilyTokens = request("POST", "/auth/v1/verify",
        body = JSONObject().put("email", email).put("token", code).put("type", "email")).tokens()

    fun refresh(refreshToken: String): NestFamilyTokens = request("POST", "/auth/v1/token?grant_type=refresh_token",
        body = JSONObject().put("refresh_token", refreshToken)).tokens()

    fun signOut(accessToken: String) {
        request("POST", "/auth/v1/logout?scope=local", auth = accessToken)
    }

    fun me(accessToken: String): NestFamilyIdentity = readNestFamilyIdentity(request("GET", "/v1/me", accessToken))

    fun setAccountName(accessToken: String, name: String): NestFamilyIdentity =
        readNestFamilyIdentity(request("PUT", "/v1/me/profile", accessToken, JSONObject().put("display_name", name)))

    fun logoSuggestionCapabilities() =
        protect.card_locker.cardlogo.LogoSuggestionCapabilities.parse(
            request("GET", "/v1/logos/suggestions/capabilities"))

    fun suggestLogo(accessToken: String, payload: JSONObject): String {
        val response = request("POST", "/v1/logos/suggestions", accessToken, payload)
        require(response.getString("status") == "pending")
        return requireUuid(response.getString("suggestion_id"))
    }

    fun families(accessToken: String): List<NestFamilyRecord> =
        request("GET", "/v1/families", accessToken).getJSONArray("families").objects { it.family() }

    fun create(accessToken: String, id: String, name: String): NestFamilyRecord =
        request("POST", "/v1/families", accessToken,
            JSONObject().put("id", requireUuid(id)).put("name", name)).family()

    fun membership(accessToken: String, familyId: String): NestFamilyMembership =
        readNestFamilyMembership(request("GET", "${familyPath(familyId)}/members", accessToken))

    fun members(accessToken: String, familyId: String): List<NestFamilyMember> =
        membership(accessToken, familyId).members

    fun setMemberLimit(accessToken: String, familyId: String, limit: Int): NestFamilyMembership =
        readNestFamilyMembership(request("PUT", "${familyPath(familyId)}/member-limit", accessToken,
            JSONObject().put("limit", limit)))

    fun renameMember(accessToken: String, familyId: String, memberId: String, name: String): NestFamilyMembership =
        readNestFamilyMembership(request("PUT", "${familyPath(familyId)}/members/${requireUuid(memberId)}/name",
            accessToken, JSONObject().put("display_name", name)))

    fun removeMember(accessToken: String, familyId: String, memberId: String): NestFamilyMembership =
        readNestFamilyMembership(request("DELETE", "${familyPath(familyId)}/members/${requireUuid(memberId)}", accessToken))

    fun inviteByQr(accessToken: String, familyId: String): String =
        request("POST", "${familyPath(familyId)}/invites", accessToken,
            JSONObject().put("mode", "qr")).getString("token")

    fun join(accessToken: String, token: String): NestFamilyRecord =
        request("POST", "/v1/join", accessToken, JSONObject().put("token", token)).family()

    fun changes(accessToken: String, familyId: String, after: Long, limit: Int = 100): NestFamilyChanges {
        require(after >= 0 && limit in 1..100)
        val result = request("GET", "${familyPath(familyId)}/changes?after=$after&limit=$limit", accessToken)
        return NestFamilyChanges(result.getJSONArray("changes").objects { it.change() },
            result.getLong("cursor"), result.getBoolean("has_more"))
    }

    fun push(accessToken: String, familyId: String, operation: NestFamilyOperation): NestFamilyChange =
        request("POST", "${familyPath(familyId)}/changes", accessToken,
            JSONObject().put("op_id", requireUuid(operation.opId)).put("task_id", requireUuid(operation.taskId))
                .put("owner_id", requireUuid(operation.ownerId))
                .put("assignee_id", operation.assigneeId?.let(::requireUuid) ?: JSONObject.NULL)
                .put("status", operation.status).put("deleted", operation.deleted)
                .put("ciphertext", operation.ciphertext).put("base_version", operation.baseVersion)).change()

    fun records(token: String, familyId: String, cursor: Long): FamilyRecordPage {
        require(cursor >= 0)
        val data = request("GET", "${familyPath(familyId)}/records?cursor=$cursor&limit=25", token)
        return FamilyRecordPage(data.getJSONArray("changes").objects { RecordEnvelope.read(it) },
            data.getLong("cursor"), data.getBoolean("has_more"))
    }

    /** Older backends ignore record_group; require the explicit reply marker before parsing anything. */
    fun pantryRecords(token: String, familyId: String, cursor: Long): FamilyRecordPage? {
        require(cursor >= 0)
        val data = request("GET", "${familyPath(familyId)}/records?record_group=pantry&cursor=$cursor&limit=25", token)
        return readPantryRecordPage(data)
    }

    fun pushRecord(token: String, familyId: String, envelope: RecordEnvelope): RecordEnvelope =
        RecordEnvelope.read(request("POST", "${familyPath(familyId)}/records", token, envelope.encode()))

    private fun familyPath(id: String) = "/v1/families/${requireUuid(id)}"

    private fun request(method: String, path: String, auth: String? = null, body: JSONObject? = null): JSONObject {
        val connection = URI.create(baseUrl + path).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 12_000
            connection.readTimeout = 20_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            if (auth != null) connection.setRequestProperty("Authorization", "Bearer $auth")
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                val detail = if (status == 409 || status == 404) runCatching {
                    connection.errorStream?.use { input ->
                        val bytes = ByteArray(1024)
                        var size = 0
                        while (size < bytes.size) {
                            val count = input.read(bytes, size, bytes.size - size)
                            if (count <= 0) break
                            size += count
                        }
                        if (size > 0) JSONObject(String(bytes, 0, size, Charsets.UTF_8)).optString("detail") else null
                    }
                }.getOrNull() else null
                throw NestFamilyApiException(status, detail)
            }
            val payload = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (out.size() + count > 4_000_000) throw IOException("Nest response exceeds client limit")
                    out.write(buffer, 0, count)
                }
                out.toString("UTF-8")
            }
            return if (payload.isBlank()) JSONObject() else JSONObject(payload)
        } finally {
            connection.disconnect()
        }
    }

    private fun JSONObject.tokens(): NestFamilyTokens {
        val now = System.currentTimeMillis() / 1000
        return NestFamilyTokens(getString("access_token"), getString("refresh_token"),
            optLong("expires_at", now + optLong("expires_in", 3600)))
    }

    private fun JSONObject.family() = NestFamilyRecord(uuid("id"), getString("name"), getString("role"))

    private fun JSONObject.change() = NestFamilyChange(getLong("seq"), uuid("op_id"), uuid("task_id"), uuid("owner_id"),
        if (isNull("assignee_id")) null else uuid("assignee_id"),
        getString("status"), getBoolean("deleted"), getString("ciphertext"), getLong("version"))
}

private fun requireUuid(value: String): String = value.also { require(isNestUuid(it)) { "Malformed UUID" } }
private fun JSONObject.uuid(name: String): String = requireUuid(getString(name))
private inline fun <T> JSONArray.objects(read: (JSONObject) -> T): List<T> = List(length()) { read(getJSONObject(it)) }
