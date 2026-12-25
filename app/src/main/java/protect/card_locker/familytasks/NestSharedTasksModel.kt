package protect.card_locker.familytasks

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import protect.card_locker.family.NestFamilyAccountModel
import protect.card_locker.family.NestFamilyApiException
import protect.card_locker.family.NestFamilyChange
import protect.card_locker.family.NestFamilyCipher
import protect.card_locker.family.NestFamilyLocalScope
import protect.card_locker.family.NestFamilyMember
import protect.card_locker.family.NestFamilyOperation
import protect.card_locker.family.NestFamilySyncSession
import protect.card_locker.tasks.NestTasksDb
import protect.card_locker.tasks.NestTask
import java.util.UUID

internal enum class SharedTaskAction { COMPLETE, REOPEN, SUBMIT, ACCEPT, RETURN, DELETE }

internal fun SharedTaskEnvelope.result(actor: String, action: SharedTaskAction): Pair<String, Boolean>? {
    if (deleted) return null
    return when (action) {
        SharedTaskAction.COMPLETE -> if (ownerId == actor && assigneeId == null && status == "open") "done" to false else null
        SharedTaskAction.REOPEN -> if (ownerId == actor && status == "done") "open" to false else null
        SharedTaskAction.SUBMIT -> if (assigneeId == actor && status == "open") "review" to false else null
        SharedTaskAction.ACCEPT -> if (ownerId == actor && status == "review") "done" to false else null
        SharedTaskAction.RETURN -> if (ownerId == actor && status == "review") "open" to false else null
        SharedTaskAction.DELETE -> if (ownerId == actor) status to true else null
    }
}

internal data class SharedTaskRow(val envelope: SharedTaskEnvelope, val details: SharedTaskDetails, val pending: Boolean)
internal data class SharedTasksState(
    val scope: SharedTaskScope? = null,
    val rows: List<SharedTaskRow> = emptyList(),
    val members: List<NestFamilyMember> = emptyList(),
    val pendingCount: Int = 0,
    val conflicts: List<SharedTaskRow> = emptyList(),
    val unreadable: Int = 0,
    val working: Boolean = false,
    val offline: Boolean = false,
    val localError: Boolean = false
)

internal class NestSharedTasksModel(app: Application) : AndroidViewModel(app) {
    private val localTasks = NestTasksDb.get(app)
    private val store = NestSharedTasksStore.get(app)
    private val serial = Mutex()
    private val mutable = MutableStateFlow(SharedTasksState())
    val state = mutable.asStateFlow()

    fun clearView() { mutable.value = SharedTasksState() }

    suspend fun refresh(account: NestFamilyAccountModel) = withContext(Dispatchers.IO) {
        serial.withLock {
            var local: NestFamilyLocalScope? = null
            try {
                local = account.localScope()
                if (local == null) return@withLock clearView()
                if (mutable.value.scope != local.scope()) show(local)
                var session = account.syncSession() ?: return@withLock show(local, offline = true)
                if (session.scope() != local.scope()) return@withLock clearView()
                try {
                    exchange(session)
                } catch (e: NestFamilyApiException) {
                    if (e.status != 401) throw e
                    session = account.syncSession(forceRefresh = true) ?: return@withLock show(local, offline = true)
                    if (session.scope() != local.scope()) return@withLock clearView()
                    exchange(session)
                }
                val members = session.api.members(session.accessToken, session.family.id)
                if (account.localScope()?.scope() == local.scope()) show(local, members = members)
                else clearView()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                try {
                    if (local != null && failure is NestFamilyApiException && failure.status == 404) {
                        try { account.refreshAfterMissingFamily(local) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Keep offline data if server cannot confirm access. */ }
                    }
                    if (local != null && account.localScope()?.scope() == local.scope()) show(local, offline = true)
                    else clearView()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    mutable.value = SharedTasksState(localError = true)
                }
            }
        }
    }

    private fun exchange(session: NestFamilySyncSession) {
        val scope = session.scope()
        store.projection(scope).queue.filterNot { it.blocked }.forEach { q ->
            try {
                val e = q.envelope
                val result = session.api.push(session.accessToken, scope.familyId, NestFamilyOperation(
                    opId = e.opId, taskId = e.taskId, ownerId = e.ownerId, assigneeId = e.assigneeId,
                    status = e.status, deleted = e.deleted, ciphertext = e.ciphertext, baseVersion = e.version - 1
                )).envelope()
                check(result == e)
                store.acknowledge(scope, result)
            } catch (failure: NestFamilyApiException) {
                if (failure.status in setOf(400, 403, 409, 422)) store.block(scope, q.envelope.opId)
                else throw failure
            }
        }
        // Pull bounded pages; the next background/foreground refresh resumes at the committed cursor.
        repeat(10) {
            val previous = store.cursor(scope)
            val page = session.api.changes(session.accessToken, scope.familyId, previous, 25)
            check(page.cursor >= previous && (!page.hasMore || page.cursor > previous))
            val authenticated = page.changes.map { it.envelope() }
            authenticated.forEach { item ->
                // Do not advance the cursor past unauthenticated routing metadata, including tombstones.
                decode(session.familyKey, scope.familyId, item)
            }
            store.applyPage(scope, authenticated, page.cursor)
            if (!page.hasMore) return
        }
    }

    fun create(
        account: NestFamilyAccountModel, title: String, note: String, assignee: String?, onSaved: (Boolean) -> Unit
    ) = mutate(account, onSaved) { local ->
        require(title.isNotBlank() && title.length <= 160 && note.length <= 4000)
        val actor = local.account.id
        val recipient = assignee?.takeIf { it != actor }
        val e = SharedTaskEnvelope(newId(), newId(), actor, recipient, "open", false, "", 1)
        submit(local, e, SharedTaskDetails(title.trim(), note.trim()))
    }

    fun edit(
        account: NestFamilyAccountModel, row: SharedTaskRow, title: String, note: String, assignee: String?,
        onSaved: (Boolean) -> Unit
    ) = mutate(account, onSaved) { local ->
        require(title.isNotBlank() && title.length <= 160 && note.length <= 4000)
        check(!row.pending)
        val previous = store.projection(local.scope()).tasks.single { it.taskId == row.envelope.taskId }
        check(previous == row.envelope && previous.ownerId == local.account.id && previous.status == "open" && !previous.deleted)
        val recipient = assignee?.takeIf { it != previous.ownerId }
        submit(local, previous.copy(opId = newId(), assigneeId = recipient, version = previous.version + 1),
            row.details.copy(title = title.trim(), note = note.trim()))
    }

    fun act(account: NestFamilyAccountModel, row: SharedTaskRow, action: SharedTaskAction) = mutate(account, {}) { local ->
        check(!row.pending)
        val previous = store.projection(local.scope()).tasks.single { it.taskId == row.envelope.taskId }
        check(previous == row.envelope)
        val (status, deleted) = checkNotNull(previous.result(local.account.id, action))
        submit(local, previous.copy(opId = newId(), status = status, deleted = deleted, version = previous.version + 1),
            if (deleted) SharedTaskDetails("") else row.details)
    }

    fun discardConflict(account: NestFamilyAccountModel, operation: String) = mutate(account, {}) { local ->
        store.dropBlocked(local.scope(), operation)
    }

    suspend fun localTransferPreview(account: NestFamilyAccountModel, expected: SharedTaskScope):
        LocalTaskTransferPreview? = withContext(Dispatchers.IO) {
        serial.withLock {
            if (account.localScope()?.scope() != expected) return@withLock null
            val primary = localTasks.primaryMember()
            val names = localTasks.members().associate { it.id to it.name }
            val copied = store.uploaded(expected) + localTasks.importedFrom(expected.server, expected.accountId, expected.familyId)
            LocalTaskTransferPreview(expected, primary, names.getValue(primary),
                localTasks.tasks().filter { it.id !in copied && it.outgoingCopy(primary) != null }, names)
        }
    }

    fun copyToFamily(
        account: NestFamilyAccountModel, preview: LocalTaskTransferPreview, task: NestTask, recipient: String?,
        complete: (TransferResult) -> Unit
    ) = transfer(account, preview.scope, complete) { local ->
        check(localTasks.primaryMember() == preview.primaryId)
        if (task.id in localTasks.importedFrom(preview.scope.server, preview.scope.accountId, preview.scope.familyId)) return@transfer false
        val current = localTasks.tasks().single { it.id == task.id }
        check(current == task) // Review the same data that goes into the outbox.
        val detail = checkNotNull(current.outgoingCopy(preview.primaryId))
        val actor = local.account.id
        val assignee = recipient?.also { id ->
            check(id != actor && mutable.value.scope == preview.scope && mutable.value.members.any { it.id == id })
        }
        val e = SharedTaskEnvelope(newId(), newId(), actor, assignee, "open", false, "", 1)
        store.enqueueCopy(preview.scope, current.id, encrypted(local, e, detail))
    }

    fun copyToDevice(
        account: NestFamilyAccountModel, preview: LocalTaskTransferPreview, row: SharedTaskRow,
        complete: (TransferResult) -> Unit
    ) = transfer(account, preview.scope, complete) { local ->
        val source = store.localSource(preview.scope, row.envelope.taskId)
        if (source != null && localTasks.tasks().any { it.id == source }) return@transfer false
        val p = store.projection(preview.scope)
        check(p.queue.none { it.envelope.taskId == row.envelope.taskId && !it.blocked })
        val e = p.tasks.single { it.taskId == row.envelope.taskId }
        check(e == row.envelope)
        val details = decode(local.familyKey, local.family.id, e)
        val copy = checkNotNull(SharedTaskRow(e, details, false).incomingCopy(local.account.id))
        localTasks.importSharedCopy(preview.scope.server, preview.scope.accountId, preview.scope.familyId,
            e.taskId, preview.primaryId, copy, e.status == "done")
    }

    private fun transfer(
        account: NestFamilyAccountModel, expected: SharedTaskScope, onDone: (TransferResult) -> Unit,
        copy: (NestFamilyLocalScope) -> Boolean
    ) {
        var changed = false
        mutate(account, { ok ->
            onDone(if (!ok) TransferResult.FAILED else if (changed) TransferResult.COPIED else TransferResult.ALREADY_COPIED)
        }) { local ->
            check(local.scope() == expected)
            changed = copy(local)
        }
    }

    private fun mutate(
        account: NestFamilyAccountModel, onSaved: (Boolean) -> Unit, operation: (NestFamilyLocalScope) -> Unit
    ) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                serial.withLock {
                    try {
                        val local = account.localScope() ?: return@withLock false
                        operation(local)
                        if (account.localScope()?.scope() == local.scope()) show(local, offline = mutable.value.offline)
                        true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        mutable.value = mutable.value.copy(localError = true)
                        false
                    }
                }
            }
            onSaved(result)
            if (result) refresh(account)
        }
    }

    private fun submit(local: NestFamilyLocalScope, e: SharedTaskEnvelope, value: SharedTaskDetails) {
        store.enqueue(local.scope(), encrypted(local, e, value))
    }

    private fun encrypted(local: NestFamilyLocalScope, e: SharedTaskEnvelope, value: SharedTaskDetails): SharedTaskEnvelope {
        val aad = e.aad(local.family.id)
        val bytes = value.encode()
        return try {
            val cipher = NestFamilyCipher.encrypt(local.familyKey, bytes, aad)
            e.copy(ciphertext = cipher)
        } finally { bytes.fill(0) }
    }

    private fun show(
        local: NestFamilyLocalScope,
        working: Boolean = false,
        offline: Boolean = false,
        members: List<NestFamilyMember>? = null
    ) {
        val scope = local.scope()
        val p = store.projection(scope)
        val rows = p.tasks.associateBy { it.taskId }.toMutableMap()
        val activeQueue = p.queue.filterNot { it.blocked }.associateBy { it.envelope.taskId }
        activeQueue.values.forEach { rows[it.envelope.taskId] = it.envelope }
        var unreadable = 0
        fun row(e: SharedTaskEnvelope, pending: Boolean): SharedTaskRow? = try {
            SharedTaskRow(e, decode(local.familyKey, scope.familyId, e), pending)
        } catch (_: Exception) {
            unreadable++
            null
        }
        val visible = rows.values.mapNotNull { e ->
            // Authenticate metadata as well as payload before applying a tombstone or status.
            row(e, e.taskId in activeQueue)?.takeUnless { e.deleted }
        }.sortedWith(compareBy<SharedTaskRow> { when (it.envelope.status) { "review" -> 0; "open" -> 1; else -> 2 } }
            .thenBy { it.details.due }.thenBy { it.details.title })
        val conflicts = p.queue.filter { it.blocked }.mapNotNull { row(it.envelope, true) }
        mutable.value = SharedTasksState(scope, visible,
            members ?: mutable.value.members.takeIf { mutable.value.scope == scope }.orEmpty(),
            p.queue.count { !it.blocked }, conflicts, unreadable, working, offline)
    }

    private fun decode(key: String, familyId: String, e: SharedTaskEnvelope): SharedTaskDetails {
        val bytes = NestFamilyCipher.decrypt(key, e.ciphertext, e.aad(familyId))
        return try { SharedTaskDetails.decode(bytes) } finally { bytes.fill(0) }
    }

    private fun NestFamilyLocalScope.scope() = SharedTaskScope(serverUrl, account.id, family.id)
    private fun NestFamilySyncSession.scope() = SharedTaskScope(serverUrl, account.id, family.id)
    private fun NestFamilyChange.envelope() =
        SharedTaskEnvelope(opId, taskId, ownerId, assigneeId, status, deleted, ciphertext, version)
    private fun newId() = UUID.randomUUID().toString()
}
