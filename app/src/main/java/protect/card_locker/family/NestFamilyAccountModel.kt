package protect.card_locker.family

import android.app.Application
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal enum class NestFamilyProblem { INVALID_SERVER, INVALID_CODE, WRONG_SCOPE, NEED_KEY, ALREADY_HAS_KEY, RATE_LIMIT, AUTH, PERMISSION,
    NETWORK, SERVER, STORAGE, QR_SERVER_VERSION, ALREADY_MEMBER, FAMILY_FULL, MEMBER_MANAGEMENT_VERSION, LIMIT_TOO_SMALL, INVALID_NAME }

internal data class NestFamilyAccountState(
    val serverUrl: String? = null,
    val account: NestFamilyIdentity? = null,
    val families: List<NestFamilyRecord> = emptyList(),
    val activeFamily: NestFamilyRecord? = null,
    val hasFamilyKey: Boolean = false,
    val membership: NestFamilyMembership? = null,
    val busy: Boolean = true,
    val codeSent: Boolean = false,
    val pendingEmail: String? = null,
    val relogin: Boolean = false,
    val problem: NestFamilyProblem? = null,
)

internal class NestFamilyLocalScope(
    val serverUrl: String,
    val account: NestFamilyIdentity,
    val family: NestFamilyRecord,
    val familyKey: String,
)

internal class NestFamilySyncSession(
    val api: NestFamilyApi,
    val accessToken: String,
    val account: NestFamilyIdentity,
    val family: NestFamilyRecord,
    val familyKey: String,
    val serverUrl: String,
)

private class Session(
    val server: String,
    val account: NestFamilyIdentity,
    val tokens: NestFamilyTokens,
    val families: List<NestFamilyRecord> = emptyList(),
    val activeId: String? = null,
) {
    fun withTokens(next: NestFamilyTokens) = Session(server, account, next, families, activeId)
    fun withAccount(next: NestFamilyIdentity) = Session(server, next, tokens, families, activeId)
    fun withFamilies(next: List<NestFamilyRecord>, selection: String?) = Session(server, account, tokens, next, selection)

    fun encode(): String = JSONObject()
        .put("server", server).put("id", account.id).put("email", account.email)
        .put("display_name", account.displayName ?: JSONObject.NULL).put("can_edit_name", account.canEditName)
        .put("at", tokens.accessToken).put("rt", tokens.refreshToken).put("exp", tokens.expiresAt)
        .put("active", activeId ?: JSONObject.NULL)
        .put("families", JSONArray().apply {
            families.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("role", it.role)) }
        }).toString()

    companion object {
        fun read(encoded: String): Session {
            val json = JSONObject(encoded)
            val server = requireNotNull(normalizeNestServer(json.getString("server")))
            val account = readNestFamilyIdentity(json)
            val tokens = NestFamilyTokens(json.getString("at"), json.getString("rt"), json.getLong("exp"))
            val array = json.getJSONArray("families")
            val families = List(array.length()) { index ->
                val row = array.getJSONObject(index)
                NestFamilyRecord(row.getString("id").also { require(isNestUuid(it)) }, row.getString("name"), row.getString("role"))
            }
            return Session(server, account, tokens, families, if (json.isNull("active")) null else json.getString("active"))
        }
    }
}

private class FamilyActionError(val reason: NestFamilyProblem) : Exception()

/** Printable, client-only codes. Never use as a URL or attach to a network request. */
internal class NestFamilyPrivateCode(
    val serverUrl: String,
    val familyId: String,
    val key: String,
    val inviteToken: String?,
    val deviceAccountId: String?,
) {
    fun encode(): String = PREFIX + Base64.encodeToString(JSONObject().put("origin", serverUrl)
        .put("family", familyId).put("key", key)
        .put("invite", inviteToken ?: JSONObject.NULL)
        .put("account", deviceAccountId ?: JSONObject.NULL)
        .toString().toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    companion object {
        private const val PREFIX = "LUNANEST1."
        private val tokenFormat = Regex("[A-Za-z0-9_-]{20,128}")
        private val codeFormat = Regex("[A-Za-z0-9_-]+")

        fun parse(source: String): NestFamilyPrivateCode? = try {
            val code = source.trim()
            require(code.length <= 2048 && code.startsWith(PREFIX))
            val encoded = code.removePrefix(PREFIX)
            require(codeFormat.matches(encoded))
            val json = JSONObject(String(Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8))
            val server = json.getString("origin")
            require(normalizeNestServer(server) == server)
            val family = json.getString("family").also { require(isNestUuid(it)) }
            val key = json.getString("key").also { require(NestFamilyCipher.isValidKey(it)) }
            val token = if (json.isNull("invite")) null else json.getString("invite").also { require(tokenFormat.matches(it)) }
            val account = if (json.isNull("account")) null else json.getString("account").also { require(isNestUuid(it)) }
            require((token == null) != (account == null))
            NestFamilyPrivateCode(server, family, key, token, account)
        } catch (_: Exception) { null }
    }
}

internal class NestFamilyAccountModel(application: Application) : AndroidViewModel(application) {
    private val secrets = NestFamilySecrets(application)
    private val lock = Mutex()
    private val mutable = MutableStateFlow(NestFamilyAccountState())
    val state = mutable.asStateFlow()
    private var session: Session? = null
    private var pendingOtp: Pair<String, String>? = null
    private var pendingDisplayName: String? = null
    private var pendingCreation: Triple<String, String, String>? = null

    init {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    lock.withLock {
                        session = protectedStorage { secrets.loadSession()?.let(Session::read) }
                        publish()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutable.update { it.copy(problem = error.problem()) }
            } finally {
                mutable.update { it.copy(busy = false) }
            }
        }
    }

    /** The settings screen can update the stored session while the main activity is paused. */
    suspend fun restoreStoredSession() = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                session = protectedStorage { secrets.loadSession()?.let(Session::read) }
                if (session == null) mutable.value = NestFamilyAccountState(busy = false)
                else {
                    publish()
                    mutable.update { it.copy(busy = false, problem = null) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                session = null
                mutable.value = NestFamilyAccountState(busy = false, problem = error.problem())
            }
        }
    }

    /** Available offline, without refreshing or using any network credential. */
    suspend fun localScope(): NestFamilyLocalScope? = withContext(Dispatchers.IO) {
        lock.withLock { familyScope() }
    }

    /** Refresh is serialized because the Auth service can rotate refresh tokens. */
    suspend fun syncSession(forceRefresh: Boolean = false): NestFamilySyncSession? = withContext(Dispatchers.IO) {
        lock.withLock {
            val local = familyScope() ?: return@withLock null
            val authenticated = ensureAccess(forceRefresh)
            NestFamilySyncSession(NestFamilyApi(local.serverUrl), authenticated.tokens.accessToken, local.account,
                local.family, local.familyKey, local.serverUrl)
        }
    }

    /**
     * Public logo contributions do not use a card, family key or membership. Scope-check
     * the authenticated account and its exact HTTPS origin; never send a token to the
     * independently configured, potentially third-party catalog server.
     */
    suspend fun logoSuggestionCapabilities(origin: String, accountId: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            checkLogoSuggestionScope(origin, accountId)
            NestFamilyApi(origin).logoSuggestionCapabilities()
        }
    }

    suspend fun submitLogoSuggestion(origin: String, accountId: String, payload: JSONObject): String =
        withContext(Dispatchers.IO) {
            lock.withLock {
                // A resumed settings or family screen may have switched the stored account.
                session = protectedStorage { secrets.loadSession()?.let(Session::read) }
                checkLogoSuggestionScope(origin, accountId)
                authorized { api, token ->
                    checkLogoSuggestionScope(origin, accountId)
                    require(api.baseUrl == origin)
                    api.suggestLogo(token, payload)
                }
            }
        }

    private fun checkLogoSuggestionScope(origin: String, accountId: String) {
        val saved = requireSession()
        if (saved.server != origin || saved.account.id != accountId) throw FamilyActionError(NestFamilyProblem.WRONG_SCOPE)
        val catalog = protect.card_locker.cardlogo.BrandLogos.serverOrigin(getApplication<Application>())
        if (catalog != null && catalog != origin) throw FamilyActionError(NestFamilyProblem.WRONG_SCOPE)
    }

    private fun familyScope(): NestFamilyLocalScope? {
        val saved = session ?: return null
        val family = saved.families.firstOrNull { it.id == saved.activeId } ?: return null
        val key = protectedStorage { secrets.loadFamilyKey(saved.server, saved.account.id, family.id) } ?: return null
        return NestFamilyLocalScope(saved.server, saved.account, family, key)
    }

    fun requestCode(rawServer: String, rawEmail: String, rawDisplayName: String = "") = action {
        val server = normalizeNestServer(rawServer) ?: throw FamilyActionError(NestFamilyProblem.INVALID_SERVER)
        val email = rawEmail.trim()
        if (!validEmail(email)) throw FamilyActionError(NestFamilyProblem.AUTH)
        val saved = session
        if (saved != null && (saved.server != server || !saved.account.email.equals(email, ignoreCase = true))) {
            throw FamilyActionError(NestFamilyProblem.WRONG_SCOPE)
        }
        val displayName = rawDisplayName.trim().takeIf { it.isNotEmpty() }?.let(::validatedName)
        NestFamilyApi(server).requestCode(email, displayName)
        pendingDisplayName = displayName
        pendingOtp = server to email
        mutable.update { it.copy(serverUrl = server, codeSent = true, pendingEmail = email) }
    }

    fun verifyCode(rawCode: String) = action {
        val (server, email) = pendingOtp ?: throw FamilyActionError(NestFamilyProblem.AUTH)
        val code = rawCode.trim()
        if (!Regex("[0-9]{6,8}").matches(code)) throw FamilyActionError(NestFamilyProblem.AUTH)
        val api = NestFamilyApi(server)
        val tokens = try {
            api.verify(email, code)
        } catch (error: NestFamilyApiException) {
            if (error.status in setOf(400, 401, 403, 422)) throw FamilyActionError(NestFamilyProblem.AUTH)
            throw error
        }
        val me = api.me(tokens.accessToken)
        val previous = session
        if (previous != null && (previous.server != server || previous.account.id != me.id)) {
            throw FamilyActionError(NestFamilyProblem.WRONG_SCOPE)
        }
        persist(Session(server, me, tokens, previous?.families ?: emptyList(), previous?.activeId))
        pendingOtp = null
        val initialName = pendingDisplayName
        pendingDisplayName = null
        mutable.update { it.copy(codeSent = false, pendingEmail = null, relogin = false) }
        loadFamilies()
        // Don't depend on GoTrue OTP metadata behaviour, and don't override a returning
        // account's name just because it filled the optional sign-in field.
        if (me.canEditName && me.displayName == null && initialName != null) saveOwnName(initialName)
    }

    fun editLogin() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                lock.withLock {
                    pendingOtp = null
                    pendingDisplayName = null
                    mutable.update { it.copy(codeSent = false, pendingEmail = null, problem = null) }
                }
            }
        }
    }

    fun reload() = action {
        loadAccount()
        loadFamilies()
        loadMembership()
    }

    fun refreshMembership() = action {
        loadAccount()
        loadMembership()
    }

    fun setOwnName(raw: String, onSaved: () -> Unit) = action(onSuccess = onSaved) {
        saveOwnName(validatedName(raw))
        loadMembership()
    }

    private fun saveOwnName(name: String) {
        val saved = requireSession()
        if (!saved.account.canEditName) throw FamilyActionError(NestFamilyProblem.MEMBER_MANAGEMENT_VERSION)
        val updated = authorized { api, token -> api.setAccountName(token, name) }
        check(updated.id == saved.account.id && updated.canEditName && updated.displayName == name)
        persist(requireSession().withAccount(updated))
    }

    private fun loadAccount() {
        val saved = requireSession()
        val updated = authorized { api, token -> api.me(token) }
        if (updated.id != saved.account.id) throw FamilyActionError(NestFamilyProblem.WRONG_SCOPE)
        persist(requireSession().withAccount(updated))
    }

    private fun validatedName(raw: String): String = raw.trim().takeIf {
        it.length in 1..80 && it.none(Char::isISOControl)
    } ?: throw FamilyActionError(NestFamilyProblem.INVALID_NAME)

    fun renameMember(familyId: String, memberId: String, rawName: String, onSaved: () -> Unit) = action(onSuccess = onSaved) {
        val saved = requireSession()
        if (saved.activeId != familyId || saved.families.none { it.id == familyId && it.role == "admin" }) {
            throw FamilyActionError(NestFamilyProblem.PERMISSION)
        }
        val roster = mutable.value.membership
        if (roster?.capacity?.canRenameMembers != true) throw FamilyActionError(NestFamilyProblem.MEMBER_MANAGEMENT_VERSION)
        if (roster.members.none { it.id == memberId }) throw FamilyActionError(NestFamilyProblem.PERMISSION)
        val name = validatedName(rawName)
        val updated = authorized { api, token -> api.renameMember(token, familyId, memberId, name) }
        check(updated.capacity?.canRenameMembers == true && updated.members.any { it.id == memberId && it.displayName == name })
        mutable.update { it.copy(membership = updated) }
    }

    private fun loadMembership() {
        val active = requireSession().activeId ?: return
        val roster = try {
            authorized { api, token -> api.membership(token, active) }
        } catch (error: NestFamilyApiException) {
            if (error.status == 404) {
                loadFamilies()
                if (requireSession().activeId != active) return
            }
            throw error
        }
        mutable.update { it.copy(membership = roster) }
    }

    fun setMemberLimit(familyId: String, limit: Int, onSaved: () -> Unit) = action(onSuccess = onSaved) {
        val saved = requireSession()
        if (saved.activeId != familyId || saved.families.none { it.id == familyId && it.role == "admin" }) {
            throw FamilyActionError(NestFamilyProblem.PERMISSION)
        }
        val cap = mutable.value.membership?.capacity
        if (cap?.canChangeLimit != true) throw FamilyActionError(NestFamilyProblem.PERMISSION)
        if (limit < maxOf(1, cap.used)) throw FamilyActionError(NestFamilyProblem.LIMIT_TOO_SMALL)
        val updated = authorized { api, token -> api.setMemberLimit(token, familyId, limit) }
        check(updated.capacity?.canChangeLimit == true && updated.capacity.limit == limit)
        mutable.update { it.copy(membership = updated) }
    }

    fun removeMember(familyId: String, memberId: String, onRemoved: () -> Unit) = action(onSuccess = onRemoved) {
        val saved = requireSession()
        if (saved.activeId != familyId || saved.account.id == memberId ||
            saved.families.none { it.id == familyId && it.role == "admin" }) {
            throw FamilyActionError(NestFamilyProblem.PERMISSION)
        }
        val roster = mutable.value.membership
        if (roster?.capacity?.canManage != true) throw FamilyActionError(NestFamilyProblem.MEMBER_MANAGEMENT_VERSION)
        if (roster.members.none { it.id == memberId && it.role != "admin" }) {
            throw FamilyActionError(NestFamilyProblem.PERMISSION)
        }
        val updated = authorized { api, token -> api.removeMember(token, familyId, memberId) }
        check(updated.capacity?.canManage == true && updated.members.none { it.id == memberId })
        mutable.update { it.copy(membership = updated) }
    }

    /** A 404 can also mean an old server lacks a route. Only a successful family listing
     * is authoritative; keep offline data untouched if membership cannot be checked. */
    suspend fun refreshAfterMissingFamily(local: NestFamilyLocalScope) = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = session ?: return@withLock
            if (current.server == local.serverUrl && current.account.id == local.account.id &&
                current.activeId == local.family.id) loadFamilies()
        }
    }

    fun chooseFamily(id: String) = action {
        val saved = requireSession()
        if (saved.families.none { it.id == id }) throw FamilyActionError(NestFamilyProblem.WRONG_SCOPE)
        persist(saved.withFamilies(saved.families, id))
    }

    fun createFamily(rawName: String, onCreated: () -> Unit) = action(onSuccess = onCreated) {
        val name = rawName.trim()
        if (name.length !in 1..60) throw FamilyActionError(NestFamilyProblem.SERVER)
        val saved = requireSession()
        val scope = "${saved.server}:${saved.account.id}"
        val id = pendingCreation?.takeIf { it.first == scope && it.second == name }?.third ?: UUID.randomUUID().toString()
        pendingCreation = Triple(scope, name, id)
        protectedStorage {
            if (secrets.loadFamilyKey(saved.server, saved.account.id, id) == null)
                secrets.saveFamilyKey(saved.server, saved.account.id, id, NestFamilyCipher.generateKey())
        }
        val created = authorized { api, token -> api.create(token, id, name) }
        if (created.id != id) throw FamilyActionError(NestFamilyProblem.SERVER)
        saveFamilyRecord(created)
        pendingCreation = null
    }

    fun createQrInvite(onCode: (String) -> Unit) = actionWithResult(onCode) {
        val scope = familyScope() ?: throw FamilyActionError(NestFamilyProblem.NEED_KEY)
        if (scope.family.role != "admin") throw FamilyActionError(NestFamilyProblem.PERMISSION)
        val remoteToken = try {
            authorized { api, token -> api.inviteByQr(token, scope.family.id) }
        } catch (error: NestFamilyApiException) {
            if (error.status == 422) throw FamilyActionError(NestFamilyProblem.QR_SERVER_VERSION)
            throw error
        }
        NestFamilyPrivateCode(scope.serverUrl, scope.family.id, scope.familyKey, remoteToken, null).encode()
    }

    fun exportDeviceCode(onCode: (String) -> Unit) = actionWithResult(onCode) {
        val scope = familyScope() ?: throw FamilyActionError(NestFamilyProblem.NEED_KEY)
        NestFamilyPrivateCode(scope.serverUrl, scope.family.id, scope.familyKey, null, scope.account.id).encode()
    }

    fun acceptCode(text: String, onDone: () -> Unit) = action(onSuccess = onDone) {
        val code = NestFamilyPrivateCode.parse(text) ?: throw FamilyActionError(NestFamilyProblem.INVALID_CODE)
        val saved = requireSession()
        if (code.serverUrl != saved.server || (code.deviceAccountId != null && code.deviceAccountId != saved.account.id)) {
            throw FamilyActionError(NestFamilyProblem.WRONG_SCOPE)
        }
        val oldKey = protectedStorage { secrets.loadFamilyKey(saved.server, saved.account.id, code.familyId) }
        if (oldKey != null && oldKey != code.key) throw FamilyActionError(NestFamilyProblem.ALREADY_HAS_KEY)
        val family = if (code.inviteToken != null) {
            try {
                authorized { api, token -> api.join(token, code.inviteToken) }
            } catch (error: NestFamilyApiException) {
                when (error.status) {
                    404, 410 -> throw FamilyActionError(NestFamilyProblem.INVALID_CODE)
                    409 -> throw FamilyActionError(if (error.detail == "family_full") NestFamilyProblem.FAMILY_FULL
                        else NestFamilyProblem.ALREADY_MEMBER)
                    else -> throw error
                }
            }
        } else {
            authorized { api, token -> api.families(token) }.firstOrNull { it.id == code.familyId }
                ?: throw FamilyActionError(NestFamilyProblem.PERMISSION)
        }
        if (family.id != code.familyId) throw FamilyActionError(NestFamilyProblem.WRONG_SCOPE)
        protectedStorage { secrets.saveFamilyKey(saved.server, saved.account.id, family.id, code.key) }
        saveFamilyRecord(family)
    }

    fun signOut() {
        val access = state.value
        if (access.busy || access.account == null) return
        action {
            val previous = session
            protectedStorage { secrets.clearSession() }
            session = null
            pendingOtp = null
            pendingDisplayName = null
            pendingCreation = null
            mutable.update { NestFamilyAccountState(serverUrl = it.serverUrl, busy = true) }
            if (previous != null) {
                // Device-local logout works offline. Auth also revokes this session when reachable.
                viewModelScope.launch(Dispatchers.IO) {
                    try { NestFamilyApi(previous.server).signOut(previous.tokens.accessToken) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Remote sign-out is best-effort while offline. */ }
                }
            }
        }
    }

    private fun validEmail(email: String) =
        email.length in 3..254 && email.count { it == '@' } == 1 && email.none { it.isWhitespace() || it.isISOControl() }

    private fun saveFamilyRecord(family: NestFamilyRecord) {
        val current = requireSession()
        persist(current.withFamilies(current.families.filterNot { it.id == family.id } + family, family.id))
    }

    private fun loadFamilies() {
        val families = authorized { api, token -> api.families(token) }
        val current = requireSession()
        persist(current.withFamilies(families, current.activeId?.takeIf { id -> families.any { it.id == id } }
            ?: families.firstOrNull()?.id))
    }

    private fun requireSession() = session ?: throw FamilyActionError(NestFamilyProblem.AUTH)

    private fun ensureAccess(forceRefresh: Boolean = false): Session {
        val saved = requireSession()
        if (!forceRefresh && saved.tokens.expiresAt > System.currentTimeMillis() / 1000 + 60) return saved
        val tokens = try {
            NestFamilyApi(saved.server).refresh(saved.tokens.refreshToken)
        } catch (error: NestFamilyApiException) {
            if (error.status in setOf(400, 401, 403)) mutable.update { it.copy(relogin = true) }
            throw error
        }
        val updated = saved.withTokens(tokens)
        persist(updated)
        mutable.update { it.copy(relogin = false) }
        return updated
    }

    private fun <T> authorized(operation: (NestFamilyApi, String) -> T): T {
        val current = ensureAccess()
        val api = NestFamilyApi(current.server)
        return try {
            operation(api, current.tokens.accessToken)
        } catch (error: NestFamilyApiException) {
            if (error.status != 401) throw error
            operation(api, ensureAccess(forceRefresh = true).tokens.accessToken)
        }
    }

    private fun persist(value: Session) {
        protectedStorage { secrets.saveSession(value.encode()) }
        session = value
        publish()
    }

    private fun publish() {
        val saved = session ?: return
        val family = saved.families.firstOrNull { it.id == saved.activeId }
        // Render account and family even if the device has lost access to the key.
        val hasKey = if (family == null) false else protectedStorage {
            secrets.loadFamilyKey(saved.server, saved.account.id, family.id) != null
        }
        mutable.update {
            it.copy(serverUrl = saved.server, account = saved.account, families = saved.families,
                activeFamily = family, hasFamilyKey = hasKey,
                membership = it.membership.takeIf { _ -> it.account?.id == saved.account.id &&
                    it.serverUrl == saved.server && it.activeFamily?.id == family?.id })
        }
    }

    private fun <T> protectedStorage(operation: () -> T): T = try {
        operation()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        throw FamilyActionError(NestFamilyProblem.STORAGE)
    }

    private fun action(onSuccess: (() -> Unit)? = null, operation: () -> Unit) =
        actionWithResult({ onSuccess?.invoke() }, operation)

    private fun <T> actionWithResult(onSuccess: (T) -> Unit, operation: () -> T) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, problem = null) }
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { lock.withLock { operation() } }
                onSuccess(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutable.update { it.copy(problem = error.problem()) }
            } finally {
                mutable.update { it.copy(busy = false) }
            }
        }
    }

    private fun Exception.problem(): NestFamilyProblem = when (this) {
        is FamilyActionError -> reason
        is NestFamilyApiException -> when (status) {
            401 -> NestFamilyProblem.AUTH
            403, 404 -> NestFamilyProblem.PERMISSION
            409 -> when (detail) {
                "family_full" -> NestFamilyProblem.FAMILY_FULL
                "family_limit_below_occupancy" -> NestFamilyProblem.LIMIT_TOO_SMALL
                else -> NestFamilyProblem.SERVER
            }
            410 -> NestFamilyProblem.INVALID_CODE
            429 -> NestFamilyProblem.RATE_LIMIT
            else -> NestFamilyProblem.SERVER
        }
        is IOException -> NestFamilyProblem.NETWORK
        else -> NestFamilyProblem.SERVER
    }
}
