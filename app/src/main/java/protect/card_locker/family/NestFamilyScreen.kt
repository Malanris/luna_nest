package protect.card_locker.family

import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import protect.card_locker.R

private enum class FamilyDialog { SERVER, CREATE, INVITE, JOIN, DEVICE, SIGNOUT }

@Composable
internal fun NestFamilyScreen(model: NestFamilyAccountModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by model.state.collectAsState()
    val context = LocalContext.current
    val scanPrompt = stringResource(R.string.nest_family_scan)
    val sharePrompt = stringResource(R.string.nest_family_share_private)
    var selfHost by remember { mutableStateOf(false) }
    var server by remember(state.serverUrl) { mutableStateOf(state.serverUrl.orEmpty()) }
    var email by remember(state.account?.id) { mutableStateOf((state.pendingEmail ?: state.account?.email).orEmpty()) }
    var displayName by remember { mutableStateOf("") }
    var otp by remember { mutableStateOf("") }
    var form by remember { mutableStateOf("") }
    var dialog by remember { mutableStateOf<FamilyDialog?>(null) }
    var privateCode by remember { mutableStateOf<String?>(null) }
    var inviteCode by remember { mutableStateOf(false) }
    var invalidServer by remember { mutableStateOf(false) }
    var pendingScan by remember { mutableStateOf<String?>(null) }
    var memberToRemove by remember(state.account?.id, state.activeFamily?.id) {
        mutableStateOf<NestFamilyMember?>(null)
    }
    var limitEdit by remember(state.account?.id, state.activeFamily?.id) { mutableStateOf<String?>(null) }
    var ownNameEdit by remember(state.account?.id) { mutableStateOf<String?>(null) }
    var promptedOwnName by remember(state.account?.id) { mutableStateOf(false) }
    var memberRename by remember(state.account?.id, state.activeFamily?.id) {
        mutableStateOf<Pair<NestFamilyMember, String>?>(null)
    }
    val memberRemovedText = stringResource(R.string.nest_family_member_removed)
    LaunchedEffect(state.account?.id, state.activeFamily?.id, state.relogin) {
        val familyId = state.activeFamily?.id
        val accountId = state.account?.id
        if (accountId != null && !state.relogin) {
            val ready = model.state.first { !it.busy }
            if (ready.account?.id == accountId && ready.activeFamily?.id == familyId && !ready.relogin) model.refreshMembership()
        }
    }
    LaunchedEffect(state.account?.id, state.account?.displayName, state.account?.canEditName, state.busy, state.relogin, dialog) {
        if (!promptedOwnName && !state.busy && !state.relogin && dialog == null &&
            state.account?.canEditName == true && state.account?.displayName == null) {
            promptedOwnName = true
            ownNameEdit = ""
        }
    }
    val joinedText = stringResource(R.string.nest_family_code_accepted)
    val copiedText = stringResource(R.string.nest_family_code_copied)
    val scanner = rememberLauncherForActivityResult(ScanContract()) {
        val scanned = privateCodeFromScan(it.contents)
        if (scanned != null) {
            // Scanner results can arrive after this dialog was recreated. Restore the
            // join dialog and queue submission until the account model is ready.
            form = scanned
            dialog = FamilyDialog.JOIN
            pendingScan = form
        }
    }
    fun submitPrivateCode(value: String) {
        model.acceptCode(value) {
            dialog = null
            form = ""
            Toast.makeText(context, joinedText, Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(pendingScan, state.busy) {
        val value = pendingScan
        if (value != null && !state.busy) {
            pendingScan = null
            submitPrivateCode(value)
        }
    }
    val hasAccount = state.account != null
    val inLogin = selfHost || state.relogin || state.codeSent

    LaunchedEffect(state.account?.id, state.relogin) {
        if (state.relogin) selfHost = true
        if (state.account != null && !state.relogin) otp = ""
    }

    fun open(target: FamilyDialog) {
        form = ""
        dialog = target
    }

    Column(modifier.fillMaxSize().imePadding().testTag("nest_family_screen")) {
        Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.nest_family_back))
            }
            Text(stringResource(R.string.nest_family_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (state.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        HorizontalDivider()
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!hasAccount && !inLogin) {
                    FamilyPanel(R.string.nest_family_local, R.string.nest_family_local_help)
                    FamilyPanel(R.string.nest_family_self_host, R.string.nest_family_self_host_help) {
                        Button(onClick = { selfHost = true }, modifier = Modifier.testTag("nest_family_connect"), enabled = !state.busy) {
                            Text(stringResource(R.string.nest_family_connect))
                        }
                    }
                    FamilyPanel(R.string.nest_family_cloud, R.string.nest_family_cloud_help)
                }
                if (!hasAccount && inLogin || state.relogin) {
                    Text(stringResource(if (state.relogin) R.string.nest_family_relogin else R.string.nest_family_login),
                        style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.nest_family_login_help), style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(server, { server = it.take(512); invalidServer = false }, Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text(stringResource(R.string.nest_family_server)) },
                        placeholder = { Text("https://nest.example.org") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        enabled = !state.busy && !state.codeSent && !state.relogin, isError = invalidServer)
                    if (invalidServer) Text(stringResource(R.string.nest_family_error_host), color = MaterialTheme.colorScheme.error)
                    OutlinedTextField(email, { email = it.take(254) }, Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text(stringResource(R.string.nest_family_email)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        enabled = !state.busy && !state.codeSent && !state.relogin)
                    if (!state.relogin && !state.codeSent) OutlinedTextField(displayName, { displayName = it.take(80) },
                        Modifier.fillMaxWidth().testTag("nest_family_registration_name"), singleLine = true,
                        label = { Text(stringResource(R.string.nest_family_display_name)) },
                        supportingText = { Text(stringResource(R.string.nest_family_registration_name_help)) },
                        enabled = !state.busy)
                    if (state.codeSent) {
                        OutlinedTextField(otp, { otp = it.filter(Char::isDigit).take(8) }, Modifier.fillMaxWidth(),
                            singleLine = true, label = { Text(stringResource(R.string.nest_family_email_code)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            visualTransformation = PasswordVisualTransformation(), enabled = !state.busy)
                        Button(onClick = { model.verifyCode(otp) }, enabled = !state.busy && otp.length in 6..8) {
                            Text(stringResource(R.string.nest_family_login_confirm))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { model.editLogin(); otp = "" }, enabled = !state.busy) {
                                Text(stringResource(R.string.nest_family_edit_login))
                            }
                            TextButton(onClick = { model.requestCode(server, state.pendingEmail ?: email, displayName) }, enabled = !state.busy) {
                                Text(stringResource(R.string.nest_family_send_again))
                            }
                        }
                    } else {
                        Button(onClick = {
                            if (normalizeNestServer(server) == null) invalidServer = true
                            else if (state.relogin) model.requestCode(server, email, displayName)
                            else dialog = FamilyDialog.SERVER
                        }, enabled = !state.busy && email.isNotBlank()) {
                            Text(stringResource(R.string.nest_family_request_code))
                        }
                    }
                    if (!hasAccount) TextButton(onClick = {
                        model.editLogin(); otp = ""; selfHost = false
                    }, enabled = !state.busy) { Text(stringResource(R.string.nest_family_keep_local)) }
                }
                if (hasAccount) {
                    val account = checkNotNull(state.account)
                    FamilyPanel(R.string.nest_family_signed_in, null) {
                        Text(account.displayName ?: stringResource(R.string.nest_family_name_missing),
                            style = MaterialTheme.typography.titleMedium)
                        Text(account.email, style = MaterialTheme.typography.bodyLarge)
                        if (account.canEditName && !state.relogin) {
                            TextButton(onClick = { ownNameEdit = account.displayName.orEmpty() },
                                modifier = Modifier.testTag("nest_family_edit_own_name"), enabled = !state.busy) {
                                Text(stringResource(R.string.nest_family_edit_own_name))
                            }
                        } else if (!state.relogin) {
                            Text(stringResource(R.string.nest_family_names_update_server),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        state.serverUrl?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        TextButton(onClick = { open(FamilyDialog.SIGNOUT) }, enabled = !state.busy) {
                            Text(stringResource(R.string.nest_family_signout))
                        }
                    }
                    if (!state.relogin) {
                        Text(stringResource(R.string.nest_family_groups), style = MaterialTheme.typography.titleMedium)
                        if (state.families.isEmpty()) Text(stringResource(R.string.nest_family_no_groups))
                        state.families.forEach { family ->
                            val active = state.activeFamily?.id == family.id
                            OutlinedButton(onClick = { model.chooseFamily(family.id) }, enabled = !state.busy && !active,
                                modifier = Modifier.fillMaxWidth()) {
                                Text(if (active) stringResource(R.string.nest_family_active_group, family.name) else family.name)
                            }
                        }
                        Button(onClick = { open(FamilyDialog.CREATE) }, enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.nest_family_create))
                        }
                        OutlinedButton(onClick = { open(FamilyDialog.JOIN) }, enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.nest_family_join))
                        }
                        if (state.activeFamily != null) {
                            val canInvite = state.activeFamily?.role == "admin"
                            val membership = state.membership
                            val capacity = membership?.capacity
                            FamilyPanel(R.string.nest_family_members, null) {
                                if (membership == null) {
                                    Text(stringResource(R.string.nest_family_members_not_loaded),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    Text(when {
                                        capacity == null -> stringResource(R.string.nest_family_members_count, membership.members.size)
                                        capacity.limit == null -> stringResource(R.string.nest_family_slots_unlimited, capacity.used)
                                        else -> stringResource(R.string.nest_family_slots, capacity.used, capacity.limit,
                                            checkNotNull(capacity.remaining))
                                    }, style = MaterialTheme.typography.bodyMedium)
                                    if (capacity?.canChangeLimit == true && canInvite) {
                                        TextButton(onClick = { limitEdit = (capacity.limit ?: 5).toString() },
                                            enabled = !state.busy, modifier = Modifier.testTag("nest_family_edit_limit")) {
                                            Text(stringResource(R.string.nest_family_edit_limit))
                                        }
                                    } else if (canInvite && capacity?.limit != null) {
                                        Text(stringResource(R.string.nest_family_fixed_limit),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (capacity == null) Text(stringResource(R.string.nest_family_manage_upgrade),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    membership.members.forEach { member ->
                                        HorizontalDivider()
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(if (member.id == account.id)
                                                    stringResource(R.string.nest_family_member_self, member.displayName)
                                                    else member.displayName, style = MaterialTheme.typography.bodyLarge)
                                                if (canInvite && capacity?.canRenameMembers == true) {
                                                    Text(member.accountEmail ?: stringResource(R.string.nest_family_account_waiting),
                                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                                Text(stringResource(when (member.role) {
                                                    "admin" -> R.string.nest_family_role_creator
                                                    "viewer" -> R.string.nest_family_role_viewer
                                                    else -> R.string.nest_family_role_member
                                                }), style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            if (canInvite && capacity?.canManage == true) {
                                                Column(horizontalAlignment = Alignment.End) {
                                                    if (capacity.canRenameMembers) TextButton(onClick = {
                                                        memberRename = member to member.displayName
                                                    }, enabled = !state.busy, modifier = Modifier.testTag("nest_family_rename_${member.id}")) {
                                                        Text(stringResource(R.string.nest_family_rename_member))
                                                    }
                                                    if (member.id != account.id && member.role != "admin") {
                                                        TextButton(onClick = { memberToRemove = member }, enabled = !state.busy,
                                                            modifier = Modifier.testTag("nest_family_remove_${member.id}")) {
                                                            Text(stringResource(R.string.nest_family_remove_member), color = MaterialTheme.colorScheme.error)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                TextButton(onClick = model::refreshMembership, enabled = !state.busy) {
                                    Text(stringResource(R.string.nest_family_refresh_members))
                                }
                            }
                            if (state.hasFamilyKey) {
                                if (canInvite) OutlinedButton(onClick = { open(FamilyDialog.INVITE) },
                                    enabled = !state.busy && capacity?.remaining != 0,
                                    modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.nest_family_invite))
                                }
                                OutlinedButton(onClick = { open(FamilyDialog.DEVICE) }, enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.nest_family_transfer))
                                }
                            } else {
                                Text(stringResource(R.string.nest_family_missing_key), color = MaterialTheme.colorScheme.error)
                            }
                        }
                        TextButton(onClick = model::reload, enabled = !state.busy) {
                            Text(stringResource(R.string.nest_family_refresh))
                        }
                        Text(stringResource(R.string.nest_family_experiment), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                state.problem?.let {
                    Text(stringResource(it.stringId()), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("nest_family_error"))
                }
            }
        }
    }

    ownNameEdit?.let { input ->
        if (state.account?.canEditName == true && !state.relogin) FamilyNameDialog(
            title = R.string.nest_family_edit_own_name, help = R.string.nest_family_own_name_help,
            input = input, onInput = { ownNameEdit = it }, busy = state.busy, problem = state.problem,
            onDismiss = { ownNameEdit = null },
            onSave = { model.setOwnName(input) { ownNameEdit = null } },
        )
    }
    memberRename?.let { (member, input) ->
        val familyId = state.activeFamily?.id
        if (familyId != null && state.membership?.capacity?.canRenameMembers == true) FamilyNameDialog(
            title = R.string.nest_family_rename_member, help = R.string.nest_family_member_name_help,
            input = input, onInput = { memberRename = member to it }, busy = state.busy, problem = state.problem,
            onDismiss = { memberRename = null },
            onSave = { model.renameMember(familyId, member.id, input) { memberRename = null } },
            accountLabel = member.accountEmail,
        )
    }

    limitEdit?.let { input ->
        val familyId = state.activeFamily?.id
        val capacity = state.membership?.capacity
        if (familyId != null && capacity?.canChangeLimit == true) {
            val limit = input.toIntOrNull()
            val valid = limit != null && limit >= maxOf(1, capacity.used)
            AlertDialog(
                onDismissRequest = { if (!state.busy) limitEdit = null },
                title = { Text(stringResource(R.string.nest_family_edit_limit)) },
                text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.nest_family_limit_help, capacity.used))
                    OutlinedTextField(input, { limitEdit = it.filter(Char::isDigit).take(10) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(R.string.nest_family_limit_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        isError = input.isNotEmpty() && !valid, enabled = !state.busy)
                    state.problem?.let { Text(stringResource(it.stringId()), color = MaterialTheme.colorScheme.error) }
                } },
                confirmButton = {
                    TextButton(enabled = !state.busy && valid, onClick = {
                        model.setMemberLimit(familyId, checkNotNull(limit)) { limitEdit = null }
                    }) { Text(stringResource(R.string.nest_family_save_limit)) }
                },
                dismissButton = {
                    TextButton(enabled = !state.busy, onClick = { limitEdit = null }) {
                        Text(stringResource(R.string.nest_family_cancel))
                    }
                },
            )
        }
    }

    memberToRemove?.let { member ->
        val familyId = state.activeFamily?.id
        if (familyId != null) AlertDialog(
            onDismissRequest = { if (!state.busy) memberToRemove = null },
            title = { Text(stringResource(R.string.nest_family_remove_member)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.nest_family_remove_help, member.displayName))
                state.problem?.let { Text(stringResource(it.stringId()), color = MaterialTheme.colorScheme.error) }
            } },
            confirmButton = {
                TextButton(enabled = !state.busy, onClick = {
                    model.removeMember(familyId, member.id) {
                        memberToRemove = null
                        Toast.makeText(context, memberRemovedText, Toast.LENGTH_SHORT).show()
                    }
                }) { Text(stringResource(R.string.nest_family_remove_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(enabled = !state.busy, onClick = { memberToRemove = null }) {
                    Text(stringResource(R.string.nest_family_cancel))
                }
            },
        )
    }

    val request = dialog
    if (request != null) {
        val (title, help) = request.texts()
        AlertDialog(
            onDismissRequest = { if (!state.busy) { dialog = null; form = "" } },
            title = { Text(stringResource(title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (request == FamilyDialog.SERVER) stringResource(help, normalizeNestServer(server).orEmpty())
                        else stringResource(help))
                    if (request in setOf(FamilyDialog.CREATE, FamilyDialog.JOIN)) {
                        val label = when (request) {
                            FamilyDialog.CREATE -> R.string.nest_family_name
                            else -> R.string.nest_family_private_code
                        }
                        val keyboard = when (request) {
                            FamilyDialog.JOIN -> KeyboardType.Password
                            else -> KeyboardType.Text
                        }
                        OutlinedTextField(form, { form = it.take(if (request == FamilyDialog.JOIN) 2048 else 60) }, Modifier.fillMaxWidth(),
                            enabled = !state.busy, singleLine = true, label = { Text(stringResource(label)) },
                            visualTransformation = if (request == FamilyDialog.JOIN) PasswordVisualTransformation()
                                else androidx.compose.ui.text.input.VisualTransformation.None,
                            keyboardOptions = KeyboardOptions(keyboardType = keyboard))
                        if (request == FamilyDialog.JOIN) OutlinedButton(onClick = {
                            scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false)
                                .setPrompt(scanPrompt))
                        }, enabled = !state.busy) { Text(stringResource(R.string.nest_family_scan)) }
                    }
                    state.problem?.let { Text(stringResource(it.stringId()), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                val needsForm = request in setOf(FamilyDialog.CREATE, FamilyDialog.JOIN)
                TextButton(enabled = !state.busy && (!needsForm || form.isNotBlank()), onClick = {
                    when (request) {
                        FamilyDialog.SERVER -> { dialog = null; model.requestCode(server, email, displayName) }
                        FamilyDialog.CREATE -> model.createFamily(form) { dialog = null; form = "" }
                        FamilyDialog.JOIN -> submitPrivateCode(form)
                        FamilyDialog.INVITE -> model.createQrInvite { dialog = null; inviteCode = true; privateCode = it }
                        FamilyDialog.DEVICE -> model.exportDeviceCode { dialog = null; inviteCode = false; privateCode = it }
                        FamilyDialog.SIGNOUT -> { dialog = null; selfHost = false; model.signOut() }
                    }
                }) { Text(stringResource(when (request) {
                    FamilyDialog.SIGNOUT -> R.string.nest_family_signout
                    FamilyDialog.INVITE -> R.string.nest_family_create_qr
                    else -> R.string.nest_family_continue
                })) }
            },
            dismissButton = {
                TextButton(onClick = { dialog = null; form = "" }, enabled = !state.busy) {
                    Text(stringResource(R.string.nest_family_cancel))
                }
            },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        )
    }

    LaunchedEffect(privateCode, inviteCode) {
        if (privateCode != null && inviteCode) {
            delay(300_000)
            privateCode = null
        }
    }

    privateCode?.let { code ->
        val bitmap = remember(code) { codeBitmap(code) }
        var showCode by remember(code) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { privateCode = null },
            title = { Text(stringResource(if (inviteCode) R.string.nest_family_invite else R.string.nest_family_private_code)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(if (inviteCode) R.string.nest_family_invite_share_warning
                        else R.string.nest_family_share_warning))
                    if (bitmap != null) Image(bitmap, stringResource(R.string.nest_family_private_qr),
                        Modifier.fillMaxWidth().aspectRatio(1f))
                    else Text(stringResource(R.string.nest_family_qr_error))
                    if (showCode || bitmap == null) SelectionContainer { Text(code) }
                    if (!showCode && bitmap != null) OutlinedButton(onClick = { showCode = true },
                        modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.nest_family_show_code)) }
                    OutlinedButton(onClick = {
                        val clip = privateInvitationClip(code)
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
                        Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
                    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.nest_family_copy_code)) }
                }
            },
            confirmButton = {
                if (!inviteCode) TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, code)
                    context.startActivity(Intent.createChooser(send, sharePrompt))
                }) { Text(stringResource(R.string.nest_family_share_private)) }
            },
            dismissButton = { TextButton(onClick = { privateCode = null }) { Text(stringResource(R.string.nest_family_close)) } },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        )
    }
}

@Composable
private fun FamilyNameDialog(
    title: Int, help: Int, input: String, onInput: (String) -> Unit, busy: Boolean,
    problem: NestFamilyProblem?, onDismiss: () -> Unit, onSave: () -> Unit, accountLabel: String? = null,
) {
    val valid = input.trim().length in 1..80 && input.none(Char::isISOControl)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(title)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            accountLabel?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text(stringResource(help))
            OutlinedTextField(input, { onInput(it.take(80)) }, modifier = Modifier.fillMaxWidth().testTag("nest_family_name_input"),
                label = { Text(stringResource(R.string.nest_family_person_name)) }, singleLine = true,
                enabled = !busy, isError = input.isNotEmpty() && !valid)
            problem?.let { Text(stringResource(it.stringId()), color = MaterialTheme.colorScheme.error) }
        } },
        confirmButton = { TextButton(onClick = onSave, enabled = !busy && valid) {
            Text(stringResource(R.string.nest_family_save_name))
        } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) {
            Text(stringResource(R.string.nest_family_cancel))
        } },
    )
}

@Composable
private fun FamilyPanel(title: Int, help: Int?, body: @Composable () -> Unit = {}) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            if (help != null) Text(stringResource(help), style = MaterialTheme.typography.bodyMedium)
            body()
        }
    }
}

// Do not truncate to a valid-looking maximum: oversized scans must still fail validation.
internal fun privateCodeFromScan(contents: String?): String? = contents?.takeUnless { it.isBlank() }?.take(2049)

internal fun privateInvitationClip(code: String): ClipData = ClipData.newPlainText("Luna Nest", code).apply {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    }
}

internal fun familyPrivateCodeMatrix(code: String, size: Int) =
    QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, size, size)

private fun codeBitmap(code: String): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
    val size = 440
    val matrix = familyPrivateCodeMatrix(code, size)
    val pixels = IntArray(size * size)
    for (y in 0 until size) for (x in 0 until size) {
        pixels[y * size + x] = if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
}.getOrNull()

private fun FamilyDialog.texts(): Pair<Int, Int> = when (this) {
    FamilyDialog.SERVER -> R.string.nest_family_confirm_server to R.string.nest_family_confirm_server_help
    FamilyDialog.CREATE -> R.string.nest_family_create to R.string.nest_family_create_help
    FamilyDialog.INVITE -> R.string.nest_family_invite to R.string.nest_family_invite_help
    FamilyDialog.JOIN -> R.string.nest_family_join to R.string.nest_family_join_help
    FamilyDialog.DEVICE -> R.string.nest_family_transfer to R.string.nest_family_transfer_help
    FamilyDialog.SIGNOUT -> R.string.nest_family_signout to R.string.nest_family_signout_help
}

private fun NestFamilyProblem.stringId(): Int = when (this) {
    NestFamilyProblem.INVALID_SERVER -> R.string.nest_family_error_host
    NestFamilyProblem.INVALID_CODE -> R.string.nest_family_error_code
    NestFamilyProblem.WRONG_SCOPE -> R.string.nest_family_error_scope
    NestFamilyProblem.NEED_KEY -> R.string.nest_family_missing_key
    NestFamilyProblem.ALREADY_HAS_KEY -> R.string.nest_family_error_existing_key
    NestFamilyProblem.RATE_LIMIT -> R.string.nest_family_error_rate
    NestFamilyProblem.AUTH -> R.string.nest_family_error_auth
    NestFamilyProblem.PERMISSION -> R.string.nest_family_error_permission
    NestFamilyProblem.NETWORK -> R.string.nest_family_error_network
    NestFamilyProblem.QR_SERVER_VERSION -> R.string.nest_family_error_qr_version
    NestFamilyProblem.ALREADY_MEMBER -> R.string.nest_family_error_already_member
    NestFamilyProblem.FAMILY_FULL -> R.string.nest_family_error_full
    NestFamilyProblem.LIMIT_TOO_SMALL -> R.string.nest_family_error_limit_small
    NestFamilyProblem.INVALID_NAME -> R.string.nest_family_error_invalid_name
    NestFamilyProblem.MEMBER_MANAGEMENT_VERSION -> R.string.nest_family_manage_upgrade
    NestFamilyProblem.SERVER -> R.string.nest_family_error_server
    NestFamilyProblem.STORAGE -> R.string.nest_family_error_storage
}
