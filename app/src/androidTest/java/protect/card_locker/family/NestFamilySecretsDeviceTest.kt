package protect.card_locker.family

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NestFamilySecretsDeviceTest {
    @Test
    fun keepsDifferentServerKeysSeparateAndFailsClosedWhenWrappingKeyIsLost() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val namespace = "nest_vault_test_" + UUID.randomUUID()
        val alias = namespace + "_key"
        val firstHost = "https://first.example"
        val secondHost = "https://second.example"
        val accountId = "account"
        val familyId = "family"
        val key = NestFamilyCipher.generateKey()
        val otherKey = NestFamilyCipher.generateKey()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val prefs = context.getSharedPreferences(namespace, Context.MODE_PRIVATE)

        try {
            val vault = NestFamilySecrets(context, namespace)
            assertNull(vault.loadSession())
            assertFalse(store.containsAlias(alias))
            vault.saveFamilyKey(firstHost, accountId, familyId, key)
            vault.saveFamilyKey(firstHost, accountId, familyId, key) // Retry is idempotent.
            vault.saveFamilyKey(secondHost, accountId, familyId, otherKey)
            vault.saveSession("synthetic-login")
            assertTrue(store.containsAlias(alias))
            assertTrue(prefs.all.values.none { it in listOf(key, otherKey, "synthetic-login") })

            val reloaded = NestFamilySecrets(context, namespace)
            assertEquals(key, reloaded.loadFamilyKey(firstHost, accountId, familyId))
            assertEquals(otherKey, reloaded.loadFamilyKey(secondHost, accountId, familyId))
            assertNull(reloaded.loadFamilyKey(firstHost, "another-account", familyId))
            assertEquals("synthetic-login", reloaded.loadSession())
            assertThrows(IllegalArgumentException::class.java) {
                reloaded.saveFamilyKey(firstHost, accountId, familyId, otherKey)
            }
            reloaded.clearSession()
            assertNull(reloaded.loadSession())
            assertEquals(key, reloaded.loadFamilyKey(firstHost, accountId, familyId))

            // Test-only alias, never touch the app's normal vault.
            store.deleteEntry(alias)
            assertThrows(UnrecoverableKeyException::class.java) {
                reloaded.loadFamilyKey(firstHost, accountId, familyId)
            }
            assertThrows(UnrecoverableKeyException::class.java) { reloaded.saveSession("replacement") }
            assertFalse(store.containsAlias(alias))
        } finally {
            prefs.edit().clear().commit()
            if (store.containsAlias(alias)) store.deleteEntry(alias)
        }
    }
}
