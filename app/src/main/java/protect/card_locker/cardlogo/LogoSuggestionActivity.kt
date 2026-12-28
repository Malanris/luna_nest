package protect.card_locker.cardlogo

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.json.JSONObject
import protect.card_locker.CatimaAppCompatActivity
import protect.card_locker.NestTheme
import protect.card_locker.R
import protect.card_locker.family.NestFamilyAccountModel
import protect.card_locker.family.NestFamilyApiException

internal data class SuggestionScope(val origin: String, val accountId: String)

/** No saved-card imports, automatic uploads, network-image fetches or draft persistence. */
internal class LogoSuggestionModel(application: Application) : AndroidViewModel(application) {
    var scope by mutableStateOf<SuggestionScope?>(null)
        private set
    var capabilities by mutableStateOf<LogoSuggestionCapabilities?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var selecting by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set
    var status by mutableStateOf<Int?>(null)
        private set
    var accepted by mutableStateOf(false)
        private set

    var pendingPickerScope: SuggestionScope? = null

    var brand by mutableStateOf("")
    var aliases by mutableStateOf("")
    var source by mutableStateOf("")
    var license by mutableStateOf("")
    var attribution by mutableStateOf("")
    var consent by mutableStateOf(false)
    var png by mutableStateOf<ByteArray?>(null)
        private set

    fun reset(next: SuggestionScope?) {
        if (scope == next) return
        scope = next
        pendingPickerScope = null
        capabilities = null
        loading = false
        selecting = false
        sending = false
        status = null
        accepted = false
        brand = ""; aliases = ""; source = ""; license = ""; attribution = ""; consent = false
        png = null
    }

    fun load(account: NestFamilyAccountModel, target: SuggestionScope) {
        reset(target)
        if (loading || sending || selecting || accepted) return
        loading = true
        status = null
        viewModelScope.launch {
            try {
                val result = account.logoSuggestionCapabilities(target.origin, target.accountId)
                if (scope != target) return@launch
                capabilities = result
                if (result == null) status = R.string.logo_suggestion_unavailable
                else if (license !in result.licenses) license = ""
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (scope == target) status = failure(e)
            } finally { if (scope == target) loading = false }
        }
    }

    fun select(uri: Uri, target: SuggestionScope) {
        val caps = capabilities ?: return
        if (target != scope || sending || selecting || accepted) return
        selecting = true
        png = null
        consent = false
        status = null
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    require(uri.scheme == "content")
                    requireNotNull(resolver.openInputStream(uri)).use { PublicLogoPng.normalize(it, caps) }
                }
                if (target == scope) png = result
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (target == scope) status = R.string.logo_suggestion_image_error }
            finally { if (target == scope) selecting = false }
        }
    }

    fun forgetImage() {
        png = null
        consent = false
    }

    fun send(account: NestFamilyAccountModel, target: SuggestionScope) {
        val caps = capabilities ?: return
        val bytes = png ?: return
        if (target != scope || sending || selecting || loading || accepted || !consent) return
        val body: JSONObject = try {
            LogoSuggestionForm(brand, aliases, source, license, attribution).payload(caps, bytes)
        } catch (_: Exception) {
            status = R.string.logo_suggestion_invalid
            return
        }
        sending = true
        consent = false
        status = null
        viewModelScope.launch {
            try {
                account.submitLogoSuggestion(target.origin, target.accountId, body)
                if (scope == target) {
                    accepted = true
                    brand = ""; aliases = ""; source = ""; license = ""; attribution = ""; png = null
                    status = R.string.logo_suggestion_pending
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (scope == target) status = failure(e)
            } finally { if (scope == target) sending = false }
        }
    }

    private fun failure(error: Exception): Int = when ((error as? NestFamilyApiException)?.status) {
        400, 413, 422 -> R.string.logo_suggestion_invalid
        401, 403 -> R.string.logo_suggestion_signin
        404, 405, 503 -> R.string.logo_suggestion_unavailable
        429 -> R.string.logo_suggestion_rate_limited
        else -> R.string.logo_suggestion_network_error
    }
}

class LogoSuggestionActivity : CatimaAppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        val account = ViewModelProvider(this)[NestFamilyAccountModel::class.java]
        val draft = ViewModelProvider(this)[LogoSuggestionModel::class.java]
        setContentView(ComposeView(this).apply {
            setContent {
                val state by account.state.collectAsState()
                val catalog = BrandLogos.serverOrigin(this@LogoSuggestionActivity)
                val origin = state.serverUrl
                val id = state.account?.id
                val differentServer = catalog != null && origin != null && catalog != origin
                val scope = if (origin != null && id != null && !differentServer)
                    SuggestionScope(origin, id) else null
                LaunchedEffect(scope, state.busy) {
                    if (!state.busy) {
                        if (scope == null) draft.reset(null)
                        else if (draft.scope != scope || draft.capabilities == null && draft.status == null)
                            draft.load(account, scope)
                    }
                }
                val choose = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                    val pickedFor = draft.pendingPickerScope
                    draft.pendingPickerScope = null
                    if (uri != null && pickedFor != null && pickedFor == scope) draft.select(uri, pickedFor)
                }
                NestTheme(this@LogoSuggestionActivity) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
                            .verticalScroll(rememberScrollState()).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            TextButton(onClick = { finish() }) { Text(stringResource(android.R.string.cancel)) }
                            Text(stringResource(R.string.logo_suggestion_title), style = MaterialTheme.typography.headlineSmall)
                            Text(stringResource(R.string.logo_suggestion_intro))
                            when {
                                state.busy || draft.loading -> CircularProgressIndicator()
                                differentServer -> Text(stringResource(R.string.logo_suggestion_wrong_server))
                                scope == null -> Text(stringResource(R.string.logo_suggestion_signin))
                                else -> {
                                    Text(stringResource(R.string.logo_suggestion_destination, scope.origin),
                                        style = MaterialTheme.typography.bodyMedium)
                                    draft.status?.let { message ->
                                        Text(stringResource(message),
                                            color = if (draft.accepted) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.error)
                                    }
                                    if (draft.accepted) {
                                        Button(onClick = { finish() }) { Text(stringResource(android.R.string.ok)) }
                                    } else if (draft.capabilities == null || scope != draft.scope) {
                                        TextButton(onClick = { draft.load(account, scope) }) {
                                            Text(stringResource(R.string.logo_suggestion_retry))
                                        }
                                    } else {
                                        val caps = requireNotNull(draft.capabilities)
                                        val enabled = !draft.sending && !draft.selecting
                                        OutlinedTextField(draft.brand, { draft.brand = it.take(100); draft.consent = false },
                                            label = { Text(stringResource(R.string.logo_suggestion_brand)) },
                                            singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth())
                                        OutlinedTextField(draft.aliases, { draft.aliases = it.take(1600); draft.consent = false },
                                            label = { Text(stringResource(R.string.logo_suggestion_aliases)) },
                                            singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth())
                                        OutlinedTextField(draft.source, { draft.source = it.take(1024); draft.consent = false },
                                            label = { Text(stringResource(R.string.logo_suggestion_source)) },
                                            singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth())
                                        OutlinedTextField(draft.attribution, { draft.attribution = it.take(1200); draft.consent = false },
                                            label = { Text(stringResource(R.string.logo_suggestion_attribution)) },
                                            enabled = enabled, modifier = Modifier.fillMaxWidth())
                                        var showLicenses by remember { mutableStateOf(false) }
                                        Box {
                                            OutlinedButton(onClick = { showLicenses = true }, enabled = enabled) {
                                                Text(draft.license.ifEmpty { stringResource(R.string.logo_suggestion_license) })
                                            }
                                            DropdownMenu(expanded = showLicenses, onDismissRequest = { showLicenses = false }) {
                                                caps.licenses.forEach { license ->
                                                    DropdownMenuItem(text = { Text(license) }, onClick = {
                                                        draft.license = license
                                                        draft.consent = false
                                                        showLicenses = false
                                                    })
                                                }
                                            }
                                        }
                                        val preview = remember(draft.png) {
                                            draft.png?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                                        }
                                        preview?.let {
                                            Surface(color = androidx.compose.ui.graphics.Color.White,
                                                shape = MaterialTheme.shapes.medium) {
                                                Image(it.asImageBitmap(), stringResource(R.string.logo_suggestion_preview),
                                                    modifier = Modifier.size(160.dp).padding(8.dp))
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(onClick = { draft.pendingPickerScope = scope; choose.launch("image/*") }, enabled = enabled) {
                                                Text(stringResource(R.string.logo_suggestion_pick))
                                            }
                                            if (draft.png != null) TextButton(onClick = draft::forgetImage, enabled = enabled) {
                                                Text(stringResource(R.string.logo_suggestion_remove))
                                            }
                                        }
                                        if (draft.selecting || draft.sending) CircularProgressIndicator()
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(draft.consent, { draft.consent = it }, enabled = enabled)
                                            Text(stringResource(R.string.logo_suggestion_consent),
                                                modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                        }
                                        Button(onClick = { draft.send(account, scope) },
                                            enabled = enabled && draft.png != null && draft.consent &&
                                                listOf(draft.brand, draft.source, draft.license, draft.attribution).all { it.isNotBlank() },
                                            modifier = Modifier.fillMaxWidth()) {
                                            Text(stringResource(R.string.logo_suggestion_send))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        })
    }

    companion object {
        fun intent(context: Context) = Intent(context, LogoSuggestionActivity::class.java)
    }
}
