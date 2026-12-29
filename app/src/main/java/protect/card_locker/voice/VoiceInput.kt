package protect.card_locker.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import protect.card_locker.R
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private const val SAMPLE_RATE = 16000
private const val MAX_SAMPLES = SAMPLE_RATE * 20
private fun Context.lifecycleOwner(): LifecycleOwner? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is LifecycleOwner) return current
        val next = current.baseContext ?: break
        if (next === current) break
        current = next
    }
    return current as? LifecycleOwner
}

@SuppressLint("MissingPermission")
private suspend fun recordAndRecognize(context: Context, lang: String, stop: AtomicBoolean,
                                       onDecoding: suspend () -> Unit): String = withContext(Dispatchers.IO) {
    val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (minimum <= 0) throw IOException("Microphone unavailable")
    val buffer = ShortArray(MAX_SAMPLES)
    val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 6400))
    var size = 0
    var started = false
    try {
        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IOException("Microphone unavailable")
            if (!stop.get()) {
                recorder.startRecording()
                started = true
                while (!stop.get() && size < buffer.size) {
                    ensureActive()
                    val n = recorder.read(buffer, size, minOf(1600, buffer.size - size))
                    if (n <= 0) throw IOException("Microphone read failed")
                    size += n
                }
            }
        } finally {
            if (started) runCatching { recorder.stop() }
            recorder.release()
        }
        ensureActive()
        if (size < SAMPLE_RATE / 4) return@withContext ""
        onDecoding()
        val audio = buffer.copyOf(size)
        try { OfflineVoiceModel.transcribe(context, lang, audio) } finally { audio.fill(0) }
    } finally { buffer.fill(0) }
}

internal fun defaultVoiceLanguage(language: String = Locale.getDefault().language): String =
    language.takeIf { it in setOf("ru", "en", "uk") } ?: "en"

@Composable
internal fun VoiceInputButton(enabled: Boolean = true, onText: (String) -> Unit) {
    val context = LocalContext.current
    val currentOnText by rememberUpdatedState(onText)
    val coroutine = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var lang by rememberSaveable { mutableStateOf(defaultVoiceLanguage()) }
    var recording by remember { mutableStateOf(false) }
    var decoding by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val stop = remember { AtomicBoolean(true) }
    val owner = remember(context) { context.lifecycleOwner() }
    val canUse = context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
    fun cancel() {
        stop.set(true)
        job?.cancel()
        job = null
        open = false
        recording = false
        decoding = false
        error = null
    }
    fun begin() {
        if (!open || job?.isActive == true || owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != true) return
        stop.set(false)
        error = null
        recording = true
        decoding = false
        val selected = lang
        job = coroutine.launch {
            try {
                val text = recordAndRecognize(context.applicationContext, selected, stop) {
                    withContext(Dispatchers.Main) { recording = false; decoding = true }
                }
                recording = false
                decoding = false
                if (text.isBlank()) error = R.string.nest_voice_empty
                else { open = false; currentOnText(text) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { recording = false; decoding = false; error = R.string.nest_voice_failed }
            catch (_: LinkageError) { recording = false; decoding = false; error = R.string.nest_voice_failed }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && open) begin() else if (open) error = R.string.nest_voice_permission
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) cancel() }
        owner?.lifecycle?.addObserver(observer)
        onDispose {
            owner?.lifecycle?.removeObserver(observer)
            cancel()
        }
    }
    if (canUse) {
        IconButton(onClick = { error = null; open = true }, enabled = enabled,
            modifier = Modifier.testTag("nest_voice_input")) {
            Icon(Icons.Filled.Mic, contentDescription = stringResource(R.string.nest_voice_input))
        }
    }
    if (open) AlertDialog(
        onDismissRequest = { cancel() },
        title = { Text(stringResource(R.string.nest_voice_input)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.nest_voice_privacy))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("ru" to "РУС", "en" to "ENG", "uk" to "УКР").forEach { (code, label) ->
                        FilterChip(selected = code == lang, onClick = { lang = code },
                            enabled = !recording && !decoding, label = { Text(label) })
                    }
                }
                if (recording) Text(stringResource(R.string.nest_voice_recording))
                if (decoding) { CircularProgressIndicator(); Text(stringResource(R.string.nest_voice_decoding)) }
                error?.let { Text(stringResource(it)) }
            }
        },
        confirmButton = {
            Button(enabled = !decoding, onClick = {
                if (recording) {
                    stop.set(true)
                    recording = false
                    decoding = true
                } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
                else permission.launch(Manifest.permission.RECORD_AUDIO)
            }) { Text(stringResource(if (recording) R.string.nest_voice_stop else R.string.nest_voice_start)) }
        },
        dismissButton = { TextButton(onClick = { cancel() }) { Text(stringResource(android.R.string.cancel)) } }
    )
}
