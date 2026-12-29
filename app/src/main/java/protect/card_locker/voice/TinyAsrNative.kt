package protect.card_locker.voice

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

internal object TinyAsrNative {
    init { System.loadLibrary("nest_voice") }
    external fun recognize(model: String, vad: String, language: String, pcm: ShortArray): ByteArray
}

internal fun decodeVoiceWords(json: String): String = buildString {
    json.lineSequence().filter { it.isNotBlank() }.forEach { line ->
        val words = JSONArray(line)
        for (index in 0 until words.length()) {
            val word = words.getJSONObject(index)
            val text = word.getString("text")
            if (text.isEmpty()) continue
            if (isNotEmpty() && !word.optBoolean("join") && !last().isWhitespace() && !text.first().isWhitespace()) append(' ')
            append(text)
        }
    }
}.replace(Regex("\\s+"), " ").trim()

/** Only immutable bundled weights are ever written to disk. Audio stays in RAM. */
internal object OfflineVoiceModel {
    private val lock = Any()
    private const val MODEL_HASH = "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"
    private const val VAD_HASH = "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"
    fun transcribe(context: Context, language: String, pcm: ShortArray): String = synchronized(lock) {
        require(language in setOf("ru", "en", "uk"))
        require(pcm.size in 1..320000)
        val (model, vad) = prepare(context)
        decodeVoiceWords(TinyAsrNative.recognize(model.path, vad.path, language, pcm).toString(Charsets.UTF_8))
    }
    internal fun prepare(context: Context): Pair<File, File> = synchronized(lock) {
        val folder = File(context.noBackupFilesDir, "tinyasr-8bdecc4-models").apply { mkdirs() }
        unpack(context, folder, "en-ru-uk.tzf", MODEL_HASH) to
            unpack(context, folder, "silero_vad.onnx", VAD_HASH)
    }
    private fun unpack(context: Context, folder: File, name: String, digest: String): File {
        val dest = File(folder, name)
        fun check(file: File): Boolean {
            if (!file.isFile || file.length() !in 1..65000000L) return false
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    md.update(buffer, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) } == digest
        }
        if (check(dest)) return dest
        val tmp = File.createTempFile("weights-", ".tmp", folder)
        try {
            // AGP may unpack .gz assets during merge; support either packaging form.
            val source = try { context.assets.open("tinyasr/$name") }
                catch (_: IOException) { GZIPInputStream(context.assets.open("tinyasr/$name.gz")) }
            source.use { input ->
                tmp.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > 65000000) throw IOException("Model too large")
                        output.write(buffer, 0, n)
                    }
                }
            }
            if (!check(tmp)) throw IOException("Invalid voice model")
            if (dest.exists() && !dest.delete()) throw IOException("Cannot replace voice model")
            if (!tmp.renameTo(dest)) throw IOException("Cannot install voice model")
            return dest
        } finally { tmp.delete() }
    }
}
