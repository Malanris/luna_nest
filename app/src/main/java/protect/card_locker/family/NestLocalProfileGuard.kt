package protect.card_locker.family

import android.content.Context

/** An account session and a switchable local actor must never coexist. */
internal class NestLocalProfileGuard(context: Context) {
    private val secrets = NestFamilySecrets(context.applicationContext)

    fun restrictToPrimary(): Boolean = secrets.mayHaveStoredSession()

    fun observe(onChange: () -> Unit): AutoCloseable = secrets.observeSession(onChange)
}
