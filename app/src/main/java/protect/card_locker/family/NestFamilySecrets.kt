package protect.card_locker.family

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Session and family keys are wrapped using an app-private, device-local Android Keystore key.
 * Null deliberately means no stored entry. A lost or invalidated wrapping key is an error, not
 * permission to replace it (which could leave locally cached family data unrecoverable).
 */
internal class NestFamilySecrets(context: Context, private val namespace: String = "nest_family_vault_v1") {
    private val prefs = context.applicationContext.getSharedPreferences(namespace, Context.MODE_PRIVATE)
    private val keyAlias = namespace + "_key"

    fun saveSession(encoded: String) = synchronized(lock) {
        val plaintext = encoded.toByteArray(Charsets.UTF_8)
        try {
            require(plaintext.isNotEmpty() && plaintext.size <= MAX_SESSION_BYTES) { "Invalid session size" }
            val key = wrappingKey(create = true)
            val previous = prefs.getString(SESSION_ENTRY, null)
            if (previous != null) {
                val checked = GcmEnvelope.open(key, previous, vaultAad(SESSION_ENTRY), MAX_SESSION_BYTES)
                checked.fill(0)
            }
            write(SESSION_ENTRY, GcmEnvelope.seal(key, plaintext, vaultAad(SESSION_ENTRY), MAX_SESSION_BYTES))
        } finally {
            plaintext.fill(0)
        }
    }

    fun loadSession(): String? = synchronized(lock) {
        val encrypted = prefs.getString(SESSION_ENTRY, null) ?: return@synchronized null
        val plaintext = GcmEnvelope.open(wrappingKey(), encrypted, vaultAad(SESSION_ENTRY), MAX_SESSION_BYTES)
        try {
            plaintext.toString(Charsets.UTF_8)
        } finally {
            plaintext.fill(0)
        }
    }

    fun clearSession() = synchronized(lock) {
        // A failed disk commit can still clear the in-memory preference.
        // Keep local profile switching locked until a subsequent confirmed sign-out.
        uncertainSessionClears.add(namespace)
        if (!prefs.edit().remove(SESSION_ENTRY).commit()) throw IOException("Could not clear the local session")
        uncertainSessionClears.remove(namespace)
        Unit
    }

    /** Presence is deliberately independent of token validity and key availability. */
    fun mayHaveStoredSession(): Boolean = synchronized(lock) {
        namespace in uncertainSessionClears || try {
            prefs.contains(SESSION_ENTRY)
        } catch (_: Exception) {
            true
        }
    }

    fun observeSession(onChange: () -> Unit): AutoCloseable {
        val main = Handler(Looper.getMainLooper())
        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        val notify = Runnable { if (open.get()) onChange() }
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == SESSION_ENTRY) {
                // A main-thread commit invokes listeners before clearSession resolves its fail-closed marker.
                main.post(notify)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return AutoCloseable {
            open.set(false)
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            main.removeCallbacks(notify)
        }
    }

    fun saveFamilyKey(server: String, accountId: String, familyId: String, key: String) = synchronized(lock) {
        val entry = familyEntry(server, accountId, familyId)
        val rawKey = NestFamilyCipher.decodeKey(key)
        try {
            val existing = prefs.getString(entry, null)
            if (existing != null) {
                val storedKey = GcmEnvelope.open(wrappingKey(), existing, vaultAad(entry), KEY_BYTES)
                try {
                    require(MessageDigest.isEqual(storedKey, rawKey)) { "A different family key is already installed" }
                } finally {
                    storedKey.fill(0)
                }
            } else {
                write(entry, GcmEnvelope.seal(wrappingKey(create = true), rawKey, vaultAad(entry), KEY_BYTES))
            }
        } finally {
            rawKey.fill(0)
        }
    }

    fun loadFamilyKey(server: String, accountId: String, familyId: String): String? = synchronized(lock) {
        val entry = familyEntry(server, accountId, familyId)
        val encrypted = prefs.getString(entry, null) ?: return@synchronized null
        val rawKey = GcmEnvelope.open(wrappingKey(), encrypted, vaultAad(entry), KEY_BYTES)
        try {
            if (rawKey.size != KEY_BYTES) throw IllegalStateException("Invalid stored family key")
            encodeBase64(rawKey)
        } finally {
            rawKey.fill(0)
        }
    }

    private fun wrappingKey(create: Boolean = false): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        val secret = store.getKey(keyAlias, null)
        if (secret is SecretKey) return secret
        if (!create || secret != null || store.containsAlias(keyAlias) || prefs.all.isNotEmpty()) {
            throw UnrecoverableKeyException("Local family vault key is unavailable")
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                ).setKeySize(KEY_BYTES * 8)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            generateKey()
        }
    }

    private fun write(entry: String, encrypted: String) {
        if (!prefs.edit().putString(entry, encrypted).commit()) throw IOException("Could not save to the family vault")
    }

    private fun familyEntry(server: String, accountId: String, familyId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in listOf(server, accountId, familyId)) {
            require(part.isNotBlank() && part.length <= 2048) { "Invalid family vault scope" }
            val bytes = part.toByteArray(Charsets.UTF_8)
            digest.update((bytes.size shr 8).toByte())
            digest.update(bytes.size.toByte())
            digest.update(bytes)
        }
        return "family:v1:" + encodeBase64(digest.digest())
    }

    private fun vaultAad(entry: String) = "luna-nest:vault:v1:$namespace:$entry".toByteArray(Charsets.UTF_8)

    private companion object {
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val SESSION_ENTRY = "session:v1"
        const val MAX_SESSION_BYTES = 32 * 1024
        val lock = Any()
        val uncertainSessionClears = mutableSetOf<String>()
    }
}

/** Standard AES-256-GCM via JCA, serialized as unpadded base64url(nonce || ciphertext || tag). */
internal object NestFamilyCipher {
    private const val MAX_CONTENT_BYTES = 64 * 1024
    private val random = SecureRandom()

    fun generateKey(): String {
        val raw = ByteArray(KEY_BYTES).also(random::nextBytes)
        return try {
            encodeBase64(raw)
        } finally {
            raw.fill(0)
        }
    }

    fun isValidKey(key: String): Boolean = try {
        decodeKey(key).fill(0)
        true
    } catch (_: IllegalArgumentException) {
        false
    }

    internal fun decodeKey(key: String): ByteArray =
        decodeCanonicalBase64(key, minimumBytes = KEY_BYTES, maximumBytes = KEY_BYTES)

    fun encrypt(key: String, plaintext: ByteArray, aad: ByteArray): String = withKey(key) {
        GcmEnvelope.seal(it, plaintext, aad, MAX_CONTENT_BYTES)
    }

    fun decrypt(key: String, encoded: String, aad: ByteArray): ByteArray = withKey(key) {
        GcmEnvelope.open(it, encoded, aad, MAX_CONTENT_BYTES)
    }

    private inline fun <T> withKey(encoded: String, operation: (SecretKey) -> T): T {
        val key = decodeKey(encoded)
        return try {
            operation(SecretKeySpec(key, "AES"))
        } finally {
            key.fill(0)
        }
    }
}

private const val KEY_BYTES = 32
private const val NONCE_BYTES = 12
private const val TAG_BYTES = 16
private const val MAX_AAD_BYTES = 8192
private const val BASE64_FLAGS = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
private val base64Url = Regex("[A-Za-z0-9_-]+")

private fun encodeBase64(bytes: ByteArray): String = Base64.encodeToString(bytes, BASE64_FLAGS)

private fun decodeCanonicalBase64(encoded: String, minimumBytes: Int, maximumBytes: Int): ByteArray {
    // Limit allocation and reject padding, whitespace, and encodings with nonzero unused bits.
    val minimumChars = (minimumBytes * 8 + 5) / 6
    val maximumChars = (maximumBytes * 8 + 5) / 6
    require(encoded.length in minimumChars..maximumChars && base64Url.matches(encoded)) { "Invalid base64url" }
    val raw = Base64.decode(encoded, BASE64_FLAGS)
    if (raw.size !in minimumBytes..maximumBytes || encodeBase64(raw) != encoded) {
        raw.fill(0)
        throw IllegalArgumentException("Invalid base64url")
    }
    return raw
}

private object GcmEnvelope {
    private const val ALGORITHM = "AES/GCM/NoPadding"

    fun seal(key: SecretKey, plain: ByteArray, aad: ByteArray, maximumBytes: Int): String {
        require(plain.size <= maximumBytes && aad.isNotEmpty() && aad.size <= MAX_AAD_BYTES) {
            "Invalid GCM envelope input"
        }
        val cipher = Cipher.getInstance(ALGORITHM)
        // The provider generates a fresh random IV, also required by Android Keystore.
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        if (iv == null || iv.size != NONCE_BYTES) throw GeneralSecurityException("Unexpected GCM IV length")
        cipher.updateAAD(aad)
        return encodeBase64(iv + cipher.doFinal(plain))
    }

    fun open(key: SecretKey, encoded: String, aad: ByteArray, maximumBytes: Int): ByteArray {
        require(aad.isNotEmpty() && aad.size <= MAX_AAD_BYTES) { "Invalid GCM associated data" }
        val encodedBytes = decodeCanonicalBase64(
            encoded,
            minimumBytes = NONCE_BYTES + TAG_BYTES,
            maximumBytes = maximumBytes + NONCE_BYTES + TAG_BYTES
        )
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(TAG_BYTES * 8, encodedBytes, 0, NONCE_BYTES)
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(encodedBytes, NONCE_BYTES, encodedBytes.size - NONCE_BYTES)
    }
}
