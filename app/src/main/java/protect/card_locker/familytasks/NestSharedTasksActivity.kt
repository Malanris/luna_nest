package protect.card_locker.familytasks

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import protect.card_locker.CatimaAppCompatActivity
import protect.card_locker.NestTheme
import protect.card_locker.R
import protect.card_locker.family.NestFamilyAccountModel
import protect.card_locker.family.NestFamilyScreen
import protect.card_locker.plans.planDateLabel
import protect.card_locker.tasks.NestTask
import java.time.format.FormatStyle

class NestSharedTasksActivity : CatimaAppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        val account = ViewModelProvider(this)[NestFamilyAccountModel::class.java]
        setContentView(ComposeView(this).apply {
            setContent {
                NestTheme(this@NestSharedTasksActivity) {
                    Surface(Modifier.fillMaxSize()) {
                        NestFamilyScreen(account, onBack = { finish() },
                            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding())
                    }
                }
            }
        })
    }

    companion object {
        fun intent(context: Context) = Intent(context, NestSharedTasksActivity::class.java)

    }
}

@Composable
internal fun SharedTasksScreen(
    account: NestFamilyAccountModel, model: NestSharedTasksModel, ready: Boolean,
    onAccount: () -> Unit, modifier: Modifier = Modifier
) {
    val accountState by account.state.collectAsState()
    val tasksState by model.state.collectAsState()
    val actor = accountState.account?.id
    val familyName = accountState.activeFamily?.name.orEmpty()
    val current = tasksState.takeIf {
        ready && it.scope?.familyId == accountState.activeFamily?.id &&
            it.scope?.accountId == actor && it.scope?.server == accountState.serverUrl
    } ?: SharedTasksState()
    val scope = rememberCoroutineScope()
    var add by remember(actor, accountState.activeFamily?.id) { mutableStateOf(false) }
    var editing by remember(actor, accountState.activeFamily?.id) { mutableStateOf<SharedTaskRow?>(null) }
    val memberNames = current.members.associate { it.id to it.displayName }.toMutableMap().apply {
        accountState.account?.let { identity ->
            if (get(identity.id).isNullOrBlank()) {
                identity.displayName?.takeIf { it.isNotBlank() }?.let { put(identity.id, it) }
            }
        }
    }
    val pendingCount = current.pendingCount
    var transfer by remember(current.scope) { mutableStateOf<TransferDialog?>(null) }
    var transferMessage by remember(current.scope) { mutableStateOf<Int?>(null) }
    var loadingTransfer by remember(current.scope) { mutableStateOf(false) }
    // Resolve these IDs against the current scoped rows, never retain a stale task for an action.
    var detailId by remember(current.scope) { mutableStateOf<String?>(null) }
    var deleteId by remember(current.scope) { mutableStateOf<String?>(null) }
    var conflictId by remember(current.scope) { mutableStateOf<String?>(null) }
    fun openTransfer(row: SharedTaskRow? = null) {
        val expected = current.scope ?: return
        loadingTransfer = true
        transferMessage = null
        scope.launch {
            try {
                val preview = model.localTransferPreview(account, expected)
                if (preview != null) transfer = TransferDialog(preview, row)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                transferMessage = R.string.nest_task_transfer_failed
            } finally { loadingTransfer = false }
        }
    }

    fun choose(taskId: String, action: SharedTaskMenuAction) {
        val row = current.rows.firstOrNull { it.envelope.taskId == taskId } ?: return
        if (action !in row.menuActions(actor) || (action == SharedTaskMenuAction.COPY && loadingTransfer)) return
        detailId = null
        when (action) {
            SharedTaskMenuAction.COPY -> openTransfer(row)
            SharedTaskMenuAction.EDIT -> editing = row
            SharedTaskMenuAction.DELETE -> deleteId = taskId
            else -> action.transition?.let { model.act(account, row, it) }
        }
    }

    Column(modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("nest_family_content_TASKS"),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!ready) {
            Text(stringResource(R.string.nest_shared_setup))
            Button(onClick = onAccount) { Text(stringResource(R.string.nest_shared_account)) }
            return@Column
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { add = true }, modifier = Modifier.testTag("nest_shared_new")) {
                Text(stringResource(R.string.nest_task_add))
            }
            OutlinedButton(enabled = current.scope != null && !loadingTransfer, onClick = { openTransfer() },
                modifier = Modifier.testTag("nest_task_transfer_upload")) {
                Text(stringResource(R.string.nest_task_transfer_from_device))
            }
        }
        transferMessage?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (pendingCount > 0) Text(stringResource(R.string.nest_shared_pending_count, pendingCount))
        if (current.offline) Text(stringResource(R.string.nest_shared_waiting), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (current.localError) Text(stringResource(R.string.nest_task_error), color = MaterialTheme.colorScheme.error)
        if (current.unreadable > 0) Text(stringResource(R.string.nest_shared_unreadable), color = MaterialTheme.colorScheme.error)

        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(current.conflicts, key = { "blocked-" + it.envelope.opId }) { row ->
                SharedTaskCompactCard(row = row, memberNames = memberNames,
                    isConflict = true, actions = listOf(SharedTaskMenuAction.DISCARD),
                    onOpen = { conflictId = row.envelope.opId },
                    onAction = { if (it == SharedTaskMenuAction.DISCARD) conflictId = row.envelope.opId })
            }
            if (current.rows.isEmpty() && !current.working) item {
                Text(stringResource(R.string.nest_shared_empty))
            }
            items(current.rows, key = { it.envelope.taskId }) { row ->
                SharedTaskCompactCard(row = row, memberNames = memberNames,
                    actions = row.menuActions(actor), copyEnabled = !loadingTransfer,
                    onOpen = { detailId = row.envelope.taskId },
                    onAction = { choose(row.envelope.taskId, it) })
            }
        }
    }

    // Tapping a row shows the full note and the very same authorized actions as its menu.
    current.rows.firstOrNull { it.envelope.taskId == detailId }?.let { row ->
        SharedTaskDetailsDialog(row, memberNames, row.menuActions(actor), !loadingTransfer,
            onDismiss = { detailId = null }, onAction = { choose(row.envelope.taskId, it) })
    }
    current.conflicts.firstOrNull { it.envelope.opId == conflictId }?.let { conflict ->
        SharedTaskDetailsDialog(conflict, memberNames, listOf(SharedTaskMenuAction.DISCARD),
            copyEnabled = false, isConflict = true, onDismiss = { conflictId = null },
            onAction = {
                if (it == SharedTaskMenuAction.DISCARD) {
                    conflictId = null
                    model.discardConflict(account, conflict.envelope.opId)
                }
            })
    }
    current.rows.firstOrNull { it.envelope.taskId == deleteId && SharedTaskMenuAction.DELETE in it.menuActions(actor) }?.let { row ->
        AlertDialog(onDismissRequest = { deleteId = null },
            title = { Text(stringResource(R.string.nest_task_delete)) },
            text = { Text(stringResource(R.string.nest_task_delete_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteId = null
                    model.act(account, row, SharedTaskAction.DELETE)
                }) { Text(stringResource(R.string.nest_task_delete)) }
            }, dismissButton = {
                TextButton(onClick = { deleteId = null }) { Text(stringResource(android.R.string.cancel)) }
            })
    }

    transfer?.takeIf { it.preview.scope == current.scope }?.let { dialog ->
        TaskTransferDialog(dialog, familyName, accountState.account?.email.orEmpty(), memberNames,
            onDismiss = { transfer = null },
            upload = { task, recipient, callback -> model.copyToFamily(account, dialog.preview, task, recipient, callback) },
            download = { row, callback -> model.copyToDevice(account, dialog.preview, row, callback) },
            onResult = { result ->
                transferMessage = when (result) {
                    TransferResult.COPIED -> if (dialog.remote == null) R.string.nest_task_transfer_queued
                        else R.string.nest_task_transfer_saved
                    TransferResult.ALREADY_COPIED -> R.string.nest_task_transfer_exists
                    TransferResult.FAILED -> R.string.nest_task_transfer_failed
                }
                transfer = null
            })
    }

    val edit = editing
    if (add || edit != null) {
        val taskId = edit?.envelope?.taskId
        var title by remember(taskId) { mutableStateOf(edit?.details?.title.orEmpty()) }
        var note by remember(taskId) { mutableStateOf(edit?.details?.note.orEmpty()) }
        var recipient by remember(taskId) { mutableStateOf(edit?.envelope?.assigneeId) }
        var select by remember { mutableStateOf(false) }
        var saving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf(false) }
        fun close() { add = false; editing = null }
        AlertDialog(
            onDismissRequest = { if (!saving) close() },
            title = { Text(stringResource(if (edit == null) R.string.nest_task_add else R.string.nest_shared_edit)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(title, { title = it.take(160) }, singleLine = true,
                        label = { Text(stringResource(R.string.nest_task_title)) },
                        trailingIcon = { protect.card_locker.voice.VoiceInputButton(!saving) { text ->
                            title = listOf(title.trim(), text).filter { it.isNotBlank() }.joinToString(" ").take(160)
                        } })
                    OutlinedTextField(note, { note = it.take(4000) }, maxLines = 4,
                        label = { Text(stringResource(R.string.nest_plans_note)) })
                    val candidates = current.members.filter { it.id != actor }
                    if (candidates.isNotEmpty() || recipient != null) Box {
                        OutlinedButton(onClick = { select = true }) {
                            Text(stringResource(R.string.nest_task_recipient,
                                if (recipient == null) stringResource(R.string.nest_task_myself)
                                else recipient?.let(memberNames::get) ?: stringResource(R.string.nest_shared_member)))
                        }
                        DropdownMenu(expanded = select, onDismissRequest = { select = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.nest_task_myself)) }, onClick = {
                                recipient = null; select = false
                            })
                            candidates.forEach { member ->
                                DropdownMenuItem(text = { Text(member.displayName) }, onClick = {
                                    recipient = member.id; select = false
                                })
                            }
                        }
                    }
                    if (error) Text(stringResource(R.string.nest_task_error), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                Button(enabled = title.isNotBlank() && !saving, onClick = {
                    saving = true
                    val done: (Boolean) -> Unit = { ok ->
                        if (ok) close()
                        error = !ok
                        saving = false
                    }
                    if (edit == null) model.create(account, title, note, recipient, done)
                    else model.edit(account, edit, title, note, recipient, done)
                }) { Text(stringResource(R.string.nest_shopping_save)) }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { close() }) { Text(stringResource(android.R.string.cancel)) } }
        )
    }
}

/** These are view actions; actual mutations still enforce the existing role and status rules. */
internal enum class SharedTaskMenuAction(val transition: SharedTaskAction?, val label: Int) {
    COMPLETE(SharedTaskAction.COMPLETE, R.string.nest_shared_complete),
    SUBMIT(SharedTaskAction.SUBMIT, R.string.nest_shared_submit),
    ACCEPT(SharedTaskAction.ACCEPT, R.string.nest_shared_accept),
    RETURN(SharedTaskAction.RETURN, R.string.nest_shared_return),
    REOPEN(SharedTaskAction.REOPEN, R.string.nest_shared_reopen),
    COPY(null, R.string.nest_task_transfer_to_device),
    EDIT(null, R.string.nest_shared_edit),
    DELETE(SharedTaskAction.DELETE, R.string.nest_task_delete),
    DISCARD(null, R.string.nest_shared_discard)
}

internal fun SharedTaskRow.menuActions(actor: String?): List<SharedTaskMenuAction> {
    if (pending || actor == null || envelope.deleted) return emptyList()
    return buildList {
        listOf(SharedTaskMenuAction.SUBMIT, SharedTaskMenuAction.ACCEPT, SharedTaskMenuAction.COMPLETE,
            SharedTaskMenuAction.REOPEN, SharedTaskMenuAction.RETURN).forEach { action ->
            if (envelope.result(actor, requireNotNull(action.transition)) != null) add(action)
        }
        if (incomingCopy(actor) != null) add(SharedTaskMenuAction.COPY)
        if (envelope.status == "open" && envelope.ownerId == actor) add(SharedTaskMenuAction.EDIT)
        if (envelope.result(actor, SharedTaskAction.DELETE) != null) add(SharedTaskMenuAction.DELETE)
    }
}

/** Compare account IDs, not names: two different members may share the same display name. */
internal fun SharedTaskEnvelope.peopleLabel(
    memberNames: Map<String, String>, unknownMember: String, selfPattern: String, assignedPattern: String
): String {
    fun person(id: String) = memberNames[id]?.takeIf { it.isNotBlank() } ?: unknownMember
    val recipient = assigneeId ?: ownerId
    return if (ownerId == recipient) selfPattern.format(person(ownerId))
    else assignedPattern.format(person(ownerId), person(recipient))
}

@Composable
private fun sharedTaskPeopleLabel(envelope: SharedTaskEnvelope, memberNames: Map<String, String>): String =
    envelope.peopleLabel(memberNames, stringResource(R.string.nest_shared_member),
        stringResource(R.string.nest_shared_people_self), stringResource(R.string.nest_shared_people))

@Composable
private fun taskStatus(row: SharedTaskRow, isConflict: Boolean): String {
    val state = stringResource(if (isConflict) R.string.nest_shared_conflict_short else when (row.envelope.status) {
        "review" -> R.string.nest_shared_review
        "done" -> R.string.nest_shared_done
        else -> R.string.nest_shared_open
    })
    return if (row.pending && !isConflict) "$state · ${stringResource(R.string.nest_shared_pending_short)}" else state
}

@Composable
private fun taskDatesAndPriority(row: SharedTaskRow): String {
    val date = row.details.due?.let { planDateLabel(it, FormatStyle.MEDIUM) }
    val priority = when (row.details.priority) {
        "high" -> stringResource(R.string.nest_task_priority_high)
        "low" -> stringResource(R.string.nest_task_priority_low)
        else -> null
    }
    return listOfNotNull(date, priority).joinToString(" · ")
}

@Composable
private fun SharedTaskCompactCard(row: SharedTaskRow, memberNames: Map<String,String>,
    actions: List<SharedTaskMenuAction>, onOpen: () -> Unit, onAction: (SharedTaskMenuAction) -> Unit,
    copyEnabled: Boolean = true, isConflict: Boolean = false) {
    var openMenu by remember { mutableStateOf(false) }
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth().testTag("nest_shared_task_row_${row.envelope.taskId}")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(sharedTaskPeopleLabel(row.envelope, memberNames), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(row.details.title, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                val extra = taskDatesAndPriority(row)
                Text(listOf(taskStatus(row, isConflict), extra).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (isConflict) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (actions.isNotEmpty()) Box {
                IconButton(onClick = { openMenu = true }, modifier = Modifier.testTag("nest_shared_task_menu_${row.envelope.taskId}")) {
                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.nest_shared_task_actions))
                }
                DropdownMenu(expanded = openMenu, onDismissRequest = { openMenu = false }) {
                    actions.forEach { action ->
                        DropdownMenuItem(text = { Text(stringResource(action.label)) },
                            enabled = action != SharedTaskMenuAction.COPY || copyEnabled,
                            modifier = Modifier.testTag(if (action == SharedTaskMenuAction.COPY) "nest_task_transfer_download"
                                else "nest_shared_task_action_${action.name.lowercase()}"),
                            onClick = { openMenu = false; onAction(action) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SharedTaskDetailsDialog(row: SharedTaskRow, memberNames: Map<String,String>,
    actions: List<SharedTaskMenuAction>, copyEnabled: Boolean, onDismiss: () -> Unit,
    onAction: (SharedTaskMenuAction) -> Unit, isConflict: Boolean = false) {
    AlertDialog(onDismissRequest = onDismiss, title = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(sharedTaskPeopleLabel(row.envelope, memberNames), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary)
            Text(row.details.title)
        }
    }, text = {
        Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState())
            .testTag("nest_shared_task_details"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(taskStatus(row, isConflict), color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge)
            val extra = taskDatesAndPriority(row)
            if (extra.isNotBlank()) Text(extra, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (isConflict) Text(stringResource(R.string.nest_shared_conflict), color = MaterialTheme.colorScheme.error)
            if (row.details.note.isNotBlank()) SelectionContainer { Text(row.details.note) }
            actions.forEach { action ->
                TextButton(onClick = { onAction(action) }, enabled = action != SharedTaskMenuAction.COPY || copyEnabled,
                    modifier = Modifier.fillMaxWidth()) { Text(stringResource(action.label)) }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.nest_shared_task_close)) } })
}


private data class TransferDialog(val preview: LocalTaskTransferPreview, val remote: SharedTaskRow?)

@Composable
private fun TaskTransferDialog(
    dialog: TransferDialog, familyName: String, email: String, memberNames: Map<String, String>,
    onDismiss: () -> Unit,
    upload: (NestTask, String?, (TransferResult) -> Unit) -> Unit,
    download: (SharedTaskRow, (TransferResult) -> Unit) -> Unit,
    onResult: (TransferResult) -> Unit
) {
    val preview = dialog.preview
    val remote = dialog.remote
    val profile = preview.primaryName.ifBlank { stringResource(R.string.nest_task_me) }
    var task by remember(dialog) { mutableStateOf<NestTask?>(null) }
    var recipient by remember(dialog) { mutableStateOf<String?>(null) }
    var menu by remember(dialog) { mutableStateOf(false) }
    var busy by remember(dialog) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(if (remote == null) R.string.nest_task_transfer_from_device
            else R.string.nest_task_transfer_to_device)) },
        text = {
            Column(Modifier.heightIn(max = 370.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (remote != null) {
                    Text(remote.details.title, style = MaterialTheme.typography.titleMedium)
                    remote.details.due?.let { Text(stringResource(R.string.nest_task_due_label, planDateLabel(it, FormatStyle.MEDIUM))) }
                    if (remote.details.note.isNotBlank()) Text(remote.details.note)
                    Text(stringResource(R.string.nest_task_transfer_in, familyName, profile))
                    Text(stringResource(if (remote.envelope.status == "done") R.string.nest_task_transfer_in_done
                        else R.string.nest_task_transfer_in_open))
                } else {
                    Text(stringResource(R.string.nest_task_transfer_out, profile, familyName, email))
                    if (task == null) {
                        if (preview.tasks.isEmpty()) Text(stringResource(R.string.nest_task_transfer_empty))
                        else preview.tasks.forEach { choice ->
                            OutlinedButton(enabled = !busy, onClick = { task = choice }, modifier = Modifier.fillMaxWidth()) {
                                Text(choice.details.title)
                            }
                        }
                    } else {
                        val selected = checkNotNull(task)
                        Text(selected.details.title, style = MaterialTheme.typography.titleMedium)
                        selected.details.due?.let { Text(stringResource(R.string.nest_task_due_label, planDateLabel(it, FormatStyle.MEDIUM))) }
                        if (selected.details.note.isNotBlank()) Text(selected.details.note)
                        val originalAssignee = selected.assignee?.let(preview.localNames::get)
                        if (!originalAssignee.isNullOrBlank())
                            Text(stringResource(R.string.nest_task_transfer_old_assignee, originalAssignee))
                        Box {
                            OutlinedButton(enabled = !busy, onClick = { menu = true }) {
                                Text(stringResource(R.string.nest_task_recipient,
                                    memberNames[recipient] ?: stringResource(R.string.nest_task_myself)))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.nest_task_myself)) },
                                    onClick = { recipient = null; menu = false })
                                memberNames.filterKeys { it != preview.scope.accountId }.forEach { (id, name) ->
                                    DropdownMenuItem(text = { Text(name) }, onClick = { recipient = id; menu = false })
                                }
                            }
                        }
                        Text(stringResource(R.string.nest_task_transfer_out_open))
                        TextButton(enabled = !busy, onClick = { task = null; recipient = null }) {
                            Text(stringResource(R.string.nest_task_transfer_choose_other))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (remote != null || task != null), onClick = {
                busy = true
                val result: (TransferResult) -> Unit = { busy = false; onResult(it) }
                if (remote != null) download(remote, result)
                else task?.let { upload(it, recipient, result) }
            }, modifier = Modifier.testTag("nest_task_transfer_confirm")) {
                Text(stringResource(R.string.nest_task_transfer_copy))
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } }
    )
}
