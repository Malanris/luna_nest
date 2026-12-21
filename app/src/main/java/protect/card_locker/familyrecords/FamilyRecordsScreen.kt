package protect.card_locker.familyrecords

import android.graphics.Rect
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import protect.card_locker.R
import protect.card_locker.family.NestFamilyAccountModel
import protect.card_locker.familyrecords.calendar.FamilyPlansAdapter
import protect.card_locker.familyrecords.cards.SharedCardsContent
import protect.card_locker.familyrecords.shopping.FamilyShoppingAdapter
import protect.card_locker.familytasks.SharedTaskScope

internal enum class SharedSection(val label: Int) {
    ACCOUNT(R.string.nest_shared_account),
    TASKS(R.string.nest_shared_tasks_title),
    CARDS(R.string.family_records_cards),
    SHOPPING(R.string.family_records_shopping),
    EVENTS(R.string.family_records_events)
}

@Composable
internal fun FamilyRecordsScreen(section: SharedSection, account: NestFamilyAccountModel,
    model: FamilyRecordsModel, openAccount: () -> Unit, modifier: Modifier = Modifier,
    active: Boolean = true, hinge: Rect? = null) {
    val session by account.state.collectAsState()
    val shown by model.state.collectAsState()
    val family = session.activeFamily
    val current = shown.takeIf { family != null && session.hasFamilyKey &&
        it.scope == SharedTaskScope(session.serverUrl.orEmpty(), session.account?.id.orEmpty(), family.id)
    } ?: FamilyRecordsState()
    val jobs = rememberCoroutineScope()
    var conflictOpen by remember(current.scope) { mutableStateOf(false) }
    var preview by remember(current.scope) { mutableStateOf<FamilyImport?>(null) }
    var preparing by remember(current.scope) { mutableStateOf(false) }
    var importError by remember(current.scope) { mutableStateOf(false) }
    val contentInsets = if (section == SharedSection.CARDS) Modifier.padding(horizontal = 12.dp) else Modifier
    Column(modifier.fillMaxSize().then(contentInsets)
        .testTag("nest_family_content_${section.name}"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!session.hasFamilyKey || family == null || session.account == null) {
            Text(stringResource(R.string.nest_shared_setup))
            Button(onClick = openAccount) { Text(stringResource(R.string.nest_shared_account)) }
            return@Column
        }
        if (current.serverUnavailable) Text(stringResource(R.string.family_records_server), color = MaterialTheme.colorScheme.error)
        else if (current.offline) Text(stringResource(R.string.nest_shared_waiting))
        if (shown.error) Text(stringResource(R.string.nest_task_error), color = MaterialTheme.colorScheme.error)
        if (current.waiting > 0) Text(stringResource(R.string.nest_shared_pending_count, current.waiting))
        if (current.conflicts.isNotEmpty()) TextButton(onClick = { conflictOpen = true }) {
            Text(stringResource(R.string.family_records_conflicts, current.conflicts.size))
        }
        val recordScope = current.scope
        if (recordScope == null) {
            if (!shown.error) LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        val writable = family.role != "viewer" && !current.serverUnavailable
        if (!current.activated && writable) {
            Text(stringResource(R.string.family_records_intro, family.name))
            Button(enabled = !preparing, onClick = {
                preparing = true
                importError = false
                jobs.launch {
                    try { preview = model.importPreview(recordScope, account) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { importError = true }
                    finally { preparing = false }
                }
            }) { Text(stringResource(R.string.family_records_prepare)) }
            if (importError) Text(stringResource(R.string.nest_task_error), color = MaterialTheme.colorScheme.error)
            preview?.let { all ->
                var includeNumericQr by remember(all) { mutableStateOf(false) }
                val selected = remember(all, includeNumericQr) { if (includeNumericQr) all.withNumericQr() else all }
                AlertDialog(onDismissRequest = { if (!preparing) preview = null },
                    title = { Text(stringResource(R.string.family_records_confirm_title, family.name)) },
                    text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(stringResource(R.string.family_records_counts, selected.cards, selected.lists, selected.events))
                        Text(stringResource(R.string.family_records_shared_notice))
                        if (selected.skippedCards + selected.skippedEvents > 0) Text(stringResource(R.string.family_records_skipped, selected.skippedCards, selected.skippedEvents))
                        if (selected.lostQr > 0) Text(stringResource(R.string.nest_family_qrs_not_copied, selected.lostQr))
                        if (all.numericQrs > 0) Row {
                            Checkbox(includeNumericQr, { includeNumericQr = it }, enabled = !preparing)
                            Text(stringResource(R.string.nest_family_include_numeric_qr, all.numericQrs))
                        }
                        if (selected.writes.size > 10_000) Text(stringResource(R.string.family_records_import_limit))
                        if (importError) Text(stringResource(R.string.nest_task_error), color = MaterialTheme.colorScheme.error)
                    } },
                    confirmButton = { Button(enabled = !preparing && selected.writes.size <= 10_000, onClick = {
                        preparing = true
                        model.activate(account, recordScope, selected) { ok ->
                            preparing = false; importError = !ok; if (ok) preview = null
                        }
                    }) { Text(stringResource(R.string.family_records_enable)) } },
                    dismissButton = { TextButton(enabled = !preparing, onClick = { preview = null }) {
                        Text(stringResource(android.R.string.cancel))
                    } })
            }
            return@Column
        }
        val save: (List<FamilyRecordWrite>, (Boolean) -> Unit) -> Unit = { batch, done ->
            if (writable && current.activated) model.submit(account, recordScope, batch, done = done) else done(false)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(recordScope, section) {
                when (section) {
                    SharedSection.CARDS -> SharedCardsContent(current.records, writable, recordScope)
                    SharedSection.SHOPPING -> FamilyShoppingAdapter(current.records, writable, active, hinge,
                        current.pantryAvailable, current.pantryNeedsUpgrade, save)
                    SharedSection.EVENTS -> FamilyPlansAdapter(current.records, writable, save)
                    else -> Unit
                }
            }
        }
        if (conflictOpen) AlertDialog(
            onDismissRequest = { conflictOpen = false },
            title = { Text(stringResource(R.string.family_records_conflicts, current.conflicts.size)) },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.family_records_conflict_help))
                    current.conflicts.forEach { c ->
                        if (!c.deleted) SelectionContainer { Text(c.record.payload.toString(2)) }
                        else Text(stringResource(R.string.family_records_delete_conflict))
                        TextButton(onClick = { model.discard(account, recordScope, c.operation) }) {
                            Text(stringResource(R.string.nest_shared_discard))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { conflictOpen = false }) { Text(stringResource(android.R.string.ok)) } }
        )
    }
}
