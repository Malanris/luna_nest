package protect.card_locker.nearby

import android.content.Context
import protect.card_locker.family.normalizeNestServer
import java.security.MessageDigest

internal const val NEARBY_PREFS = "nest_nearby_cards"
internal const val NEARBY_ENABLED = "enabled"
internal const val OFFLINE_ONLY = "offline_only"
internal const val SERVER_ORIGIN = "server_catalog_origin"
internal const val SERVER_SEARCH = "server_catalog_search"

internal data class NearbySearchSettings(val enabled: Boolean, val offlineOnly: Boolean, val serverOrigin: String?)

internal fun nearbySearchSettings(context: Context): NearbySearchSettings {
    val prefs = context.getSharedPreferences(NEARBY_PREFS, Context.MODE_PRIVATE)
    val origin = prefs.getString(SERVER_ORIGIN, null)?.let(::normalizeNestServer)
    return NearbySearchSettings(prefs.getBoolean(NEARBY_ENABLED, false), prefs.getBoolean(OFFLINE_ONLY, false),
        origin.takeIf { prefs.getBoolean(SERVER_SEARCH, false) })
}

internal fun chainPreferenceKey(scope: String, card: NearbyCard): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$scope\u0000${card.id}".toByteArray(Charsets.UTF_8))
    return "chain_" + digest.joinToString("") { "%02x".format(it.toInt() and 255) }
}

internal fun mapNearbyCards(context: Context, scope: String, cards: List<NearbyCard>): List<NearbyCard> {
    val prefs = context.getSharedPreferences(NEARBY_PREFS, Context.MODE_PRIVATE)
    return cards.map { card ->
        card.copy(network = prefs.getString(chainPreferenceKey(scope, card), null)
            ?.takeIf(String::isNotBlank) ?: card.title)
    }
}
