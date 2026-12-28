package protect.card_locker.nearby

import java.text.Normalizer
import java.util.Locale
import kotlin.math.*

internal data class NearbyCard(val id: String, val title: String, val network: String = title)
internal data class GeoPoint(val latitude: Double, val longitude: Double) {
    val valid get() = latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0
}
internal data class GeoFix(val point: GeoPoint, val accuracyMeters: Float)
internal data class NearbyPlace(val point: GeoPoint, val names: List<String>)
internal data class CardSuggestion(val card: NearbyCard, val distanceMeters: Double)

/** Only this rounded grid cell leaves the device; card names and exact fix stay on-device. */
internal fun roundedSearchPoint(point: GeoPoint): GeoPoint {
    require(point.valid)
    return GeoPoint(round(point.latitude * 100) / 100, round(point.longitude * 100) / 100)
}

internal fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
    val lat1 = Math.toRadians(a.latitude)
    val lat2 = Math.toRadians(b.latitude)
    val dlat = lat2 - lat1
    val dlon = Math.toRadians(b.longitude - a.longitude)
    val x = sin(dlat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dlon / 2).pow(2)
    return 2 * 6_371_000.0 * asin(sqrt(x.coerceIn(0.0, 1.0)))
}

private fun normalizeBrand(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

// Explicit aliases only. Never fuzzy-match by substring: e.g. Magnit and Magnit Cosmetic are distinct.
private val networkAliases = listOf(
    listOf("Пятёрочка", "Pyaterochka", "Пятерочка", "5ka", "5ка"),
    listOf("Магнит", "Magnit"), listOf("Магнит Косметик", "Magnit Cosmetic", "Magnit Kosmetik"),
    listOf("Перекрёсток", "Perekrestok", "Perekryostok"),
    listOf("Лента", "Lenta", "Гипер Лента", "Супер Лента", "Мини Лента"),
    listOf("ВкусВилл", "Вкус Вилл", "VkusVill"),
    listOf("Дикси", "Dixy"), listOf("Красное и Белое", "Красное & Белое", "Красное белое", "КБ", "К и Б"),
    listOf("Fix Price", "Фикс Прайс", "Фикспрайс"), listOf("DNS", "ДНС"),
    listOf("М.Видео", "М Видео", "M.Video", "M Video"),
    listOf("Л'Этуаль", "Летуаль", "L'Etoile", "Letual"),
    listOf("Рив Гош", "Rive Gauche"), listOf("Спортмастер", "Sportmaster"),
    listOf("Бристоль", "Bristol"), listOf("О Кей", "О’КЕЙ", "O'KEY", "Окей"),
    listOf("Ашан", "Auchan"), listOf("МЕТРО", "Metro Cash Carry", "Metro Cash & Carry"),
    listOf("Ригла", "Rigla"), listOf("Аптека 36.6", "36.6"),
    listOf("Читай город", "Читай-город", "Chitai-Gorod"), listOf("Детский мир", "Detsky Mir"),
    listOf("Лукойл", "Lukoil"), listOf("Газпромнефть", "Газпром нефть", "Gazpromneft"),
).flatMap { names -> names.map { normalizeBrand(it) to normalizeBrand(names.first()) } }.toMap()

private val genericNames = setOf("магазин", "shop", "store", "карта", "card", "бонусы", "аптека",
    "pharmacy", "супермаркет", "supermarket", "гипермаркет", "кафе", "cafe", "restaurant", "ресторан", "АЗС".lowercase(Locale.ROOT))

internal fun networkKey(raw: String): String? {
    val normalized = normalizeBrand(raw)
    val name = normalized.removePrefix("бонусная карта ").removePrefix("карта ").removePrefix("loyalty card ")
        .removeSuffix(" бонусная карта").removeSuffix(" карта").removeSuffix(" loyalty card")
        .removeSuffix(" card").trim()
    if (name.length < 2 || name in genericNames || !name.any(Char::isLetter)) return null
    return networkAliases[name] ?: name
}

/** Distance from the current fix to the nearest branch, up to 2 km. Unknown is not zero. */
internal fun distancesToNearbyStores(cards: List<NearbyCard>, fix: GeoFix?, places: List<NearbyPlace>): Map<String, Double> {
    if (fix == null || !fix.point.valid || !fix.accuracyMeters.isFinite() || fix.accuracyMeters !in 0f..1800f)
        return emptyMap()
    val nearest = mutableMapOf<String, Double>()
    for (place in places) {
        if (!place.point.valid) continue
        val distance = distanceMeters(fix.point, place.point)
        if (distance > 2000.0) continue
        place.names.mapNotNull(::networkKey).forEach { network ->
            nearest[network] = minOf(nearest[network] ?: Double.POSITIVE_INFINITY, distance)
        }
    }
    return cards.mapNotNull { card ->
        networkKey(card.network)?.let { nearest[it] }?.let { card.id to it }
    }.toMap()
}

/** One suggestion per card, nearest matching branch of the chain; no permanent store binding. */
internal fun matchNearbyCards(cards: List<NearbyCard>, fix: GeoFix, places: List<NearbyPlace>): List<CardSuggestion> {
    val distances = distancesToNearbyStores(cards, fix, places)
    // Precise locations: walking distance. Coarse locations: suggest likely neighbours, clearly approximate.
    val range = (fix.accuracyMeters + 350.0).coerceIn(500.0, 1800.0)
    return cards.mapNotNull { card ->
        distances[card.id]?.takeIf { it <= range }?.let { CardSuggestion(card, it) }
    }.sortedWith(compareBy<CardSuggestion> { it.distanceMeters }.thenBy { it.card.title })
}
