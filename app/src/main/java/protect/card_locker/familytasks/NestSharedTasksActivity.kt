package protect.card_locker.familytasks

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import protect.card_locker.CatimaAppCompatActivity
import protect.card_locker.NestTheme
import protect.card_locker.R
import protect.card_locker.family.NestFamilyAccountModel
import protect.card_locker.family.NestFamilyScreen
import protect.card_locker.familyrecords.FamilyRecordsModel
import protect.card_locker.familyrecords.FamilyRecordsScreen
import protect.card_locker.familyrecords.SharedSection
import protect.card_locker.plans.planDateLabel
import protect.card_locker.tasks.NestTask
import java.time.format.FormatStyle

class NestSharedTasksActivity : CatimaAppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        val account = ViewModelProvider(this)[NestFamilyAccountModel::class.java]
        val tasks = ViewModelProvider(this)[NestSharedTasksModel::class.java]
        val records = ViewModelProvider(this)[FamilyRecordsModel::class.java]
        setContentView(ComposeView(this).apply {
            setContent {
                NestTheme(this@NestSharedTasksActivity) {
                    var section by rememberSaveable { mutableStateOf(SharedSection.entries.getOrNull(intent.getIntExtra(OPEN_SECTION, -1))
                        ?: if (intent.getBooleanExtra(OPEN_TASKS, false)) SharedSection.TASKS else SharedSection.ACCOUNT) }
                    val state by account.state.collectAsState()
                    val family = state.activeFamily
                    val deviceReady = state.account != null && family != null && state.hasFamilyKey
                    val syncGroup = when (section) {
                        SharedSection.ACCOUNT -> 0
                        SharedSection.TASKS -> 1
                        else -> 2
                    }
                    LaunchedEffect(syncGroup, state.serverUrl, state.account?.id, family?.id, deviceReady) {
                        tasks.clearView()
                        records.clear()
                        if (syncGroup != 0 && deviceReady) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            while (true) {
                                if (syncGroup == 1) tasks.refresh(account) else records.refresh(account)
                                delay(if (syncGroup == 1) 8_000L else 4_000L)
                            }
                        }
                    }
                    BackHandler(section != SharedSection.ACCOUNT) { section = SharedSection.ACCOUNT }
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                            when (section) {
                                SharedSection.TASKS -> SharedTasksScreen(account, tasks, family?.name.orEmpty(), deviceReady) {
                                    section = SharedSection.ACCOUNT
                                }
                                SharedSection.ACCOUNT -> {
                                    if (state.account != null && family != null) {
                                        FlowRow(Modifier.padding(horizontal = 12.dp)) {
                                            SharedSection.entries.filter { it != SharedSection.ACCOUNT }.forEach { destination ->
                                                TextButton(onClick = { section = destination }) { Text(stringResource(destination.label)) }
                                            }
                                        }
                                    }
                                    NestFamilyScreen(account, onBack = { finish() }, modifier = Modifier.weight(1f))
                                }
                                else -> FamilyRecordsScreen(section, account, records, { section = it }) { section = SharedSection.ACCOUNT }
                            }
                        }
                    }
                }
            }
        })
    }

    companion object {
        private const val OPEN_SECTION = "nest_family_section"
        internal fun sectionIntent(context: Context, section: SharedSection) =
            Intent(context, NestSharedTasksActivity::class.java).putExtra(OPEN_SECTION, section.ordinal)
        private const val OPEN_TASKS = "show_family_tasks"
        fun intent(context: Context, tasks: Boolean = false) =
            Intent(context, NestSharedTasksActivity::class.java).putExtra(OPEN_TASKS, tasks)
    }
}

@Composable
private fun SharedTasksScreen(
    account: NestFamilyAccountModel, model: NestSharedTasksModel, familyName: String, ready: Boolean,
    onAccount: () -> Unit
) {
    val accountState by account.state.collectAsState()
    val tasksState by model.state.collectAsState()
    val actor = accountState.account?.id
    val current = tasksState.takeIf {
        ready && it.scope?.familyId == accountState.activeFamily?.id &&
            it.scope?.accountId == actor && it.scope?.server == accountState.serverUrl
    } ?: SharedTasksState()
    val scope = rememberCoroutineScope()
    var add by remember(actor, accountState.activeFamily?.id) { mutableStateOf(false) }
    var editing by remember(actor, accountState.activeFamily?.id) { mutableStateOf<SharedTaskRow?>(null) }
    val memberNames = current.members.associate { it.id to it.displayName }
    val pendingCount = current.pendingCount
    var transfer by remember(current.scope) { mutableStateOf<TransferDialog?>(null) }
    var transferMessage by remember(current.scope) { mutableStateOf<Int?>(null) }
    var loadingTransfer by remember(current.scope) { mutableStateOf(false) }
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

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onAccount) { Text(stringResource(R.string.nest_shared_account)) }
            TextButton(enabled = ready && !current.working, onClick = { scope.launch { model.refresh(account) } }) {
                Text(stringResource(R.string.nest_shared_refresh))
            }
        }
        Text(stringResource(R.string.nest_shared_tasks_title), style = MaterialTheme.typography.headlineSmall)
        if (!ready) {
            Text(stringResource(R.string.nest_shared_setup))
            Button(onClick = onAccount) { Text(stringResource(R.string.nest_shared_account)) }
            return@Column
        }
        Text(familyName, style = MaterialTheme.typography.titleMedium)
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
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        SelectionContainer {
                            Column {
                                Text(row.details.title, style = MaterialTheme.typography.titleMedium)
                                if (row.details.note.isNotBlank()) Text(row.details.note)
                            }
                        }
                        Text(stringResource(R.string.nest_shared_conflict))
                        TextButton(onClick = { model.discardConflict(account, row.envelope.opId) }) {
                            Text(stringResource(R.string.nest_shared_discard))
                        }
                    }
                }
            }
            if (current.rows.isEmpty() && !current.working) item {
                Text(stringResource(R.string.nest_shared_empty))
            }
            items(current.rows, key = { it.envelope.taskId }) { row ->
                val person = row.envelope.assigneeId
                var confirmDelete by remember { mutableStateOf(false) }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(row.details.title, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(when (row.envelope.status) {
                            "review" -> R.string.nest_shared_review
                            "done" -> R.string.nest_shared_done
                            else -> R.string.nest_shared_open
                        }), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (person != null) Text(stringResource(R.string.nest_shared_assignee,
                            if (person == actor) stringResource(R.string.nest_task_me)
                            else memberNames[person] ?: stringResource(R.string.nest_shared_member)))
                        if (row.details.note.isNotBlank()) Text(row.details.note)
                        if (!row.pending && actor != null) {
                            if (row.incomingCopy(actor) != null)
                                TextButton(enabled = !loadingTransfer, onClick = { openTransfer(row) },
                                    modifier = Modifier.testTag("nest_task_transfer_download")) {
                                    Text(stringResource(R.string.nest_task_transfer_to_device))
                                }
                            val positive = listOf(SharedTaskAction.SUBMIT, SharedTaskAction.ACCEPT, SharedTaskAction.COMPLETE,
                                SharedTaskAction.REOPEN).firstOrNull { row.envelope.result(actor, it) != null }
                            positive?.let { action ->
                                Button(onClick = { model.act(account, row, action) }) {
                                    Text(stringResource(action.label()))
                                }
                            }
                            if (row.envelope.result(actor, SharedTaskAction.RETURN) != null)
                                TextButton(onClick = { model.act(account, row, SharedTaskAction.RETURN) }) {
                                    Text(stringResource(R.string.nest_shared_return))
                                }
                            if (row.envelope.status == "open" && row.envelope.ownerId == actor)
                                TextButton(onClick = { editing = row }) { Text(stringResource(R.string.nest_shared_edit)) }
                            if (row.envelope.result(actor, SharedTaskAction.DELETE) != null)
                                TextButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.nest_task_delete)) }
                        }
                    }
                }
                if (confirmDelete) AlertDialog(
                    onDismissRequest = { confirmDelete = false },
                    title = { Text(stringResource(R.string.nest_task_delete)) },
                    text = { Text(stringResource(R.string.nest_task_delete_confirm)) },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmDelete = false
                            model.act(account, row, SharedTaskAction.DELETE)
                        }) { Text(stringResource(R.string.nest_task_delete)) }
                    },
                    dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(android.R.string.cancel)) } }
                )
            }
        }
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
                        label = { Text(stringResource(R.string.nest_task_title)) })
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

private fun SharedTaskAction.label() = when (this) {
    SharedTaskAction.SUBMIT -> R.string.nest_shared_submit
    SharedTaskAction.ACCEPT -> R.string.nest_shared_accept
    SharedTaskAction.REOPEN -> R.string.nest_shared_reopen
    SharedTaskAction.RETURN -> R.string.nest_shared_return
    SharedTaskAction.DELETE -> R.string.nest_task_delete
    SharedTaskAction.COMPLETE -> R.string.nest_shared_complete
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
