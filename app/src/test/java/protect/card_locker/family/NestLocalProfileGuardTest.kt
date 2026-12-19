package protect.card_locker.family

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NestLocalProfileGuardTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val vault = context.getSharedPreferences("nest_family_vault_v1", Context.MODE_PRIVATE)

    @Before fun resetBefore() { assertTrue(vault.edit().clear().commit()) }
    @After fun resetAfter() { assertTrue(vault.edit().clear().commit()) }

    @Test
    fun onlyAStoredSessionLocksSwitchingEvenIfItsPayloadCannotBeRead() {
        val guard = NestLocalProfileGuard(context)
        assertFalse(guard.restrictToPrimary())
        assertTrue(vault.edit().putString("family:v1:synthetic", "opaque").commit())
        assertFalse(guard.restrictToPrimary())
        assertTrue(vault.edit().putString("session:v1", "deliberately-unreadable-fixture").commit())
        assertTrue(guard.restrictToPrimary())
        NestFamilySecrets(context).clearSession()
        assertFalse(guard.restrictToPrimary())
    }

    @Test
    fun lifecycleObserverFollowsPersistentSignInAndSignOut() {
        val firstActivity = NestLocalProfileGuard(context)
        val secondActivity = NestLocalProfileGuard(context)
        val observed = mutableListOf<Boolean>()
        firstActivity.observe { observed += firstActivity.restrictToPrimary() }.use {
            assertTrue(vault.edit().putString("session:v1", "synthetic-expired-or-offline-session").commit())
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(secondActivity.restrictToPrimary())
            NestFamilySecrets(context).clearSession()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(secondActivity.restrictToPrimary())
        }
        assertEquals(listOf(true, false), observed)
    }
}
