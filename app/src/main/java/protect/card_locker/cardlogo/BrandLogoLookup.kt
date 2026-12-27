package protect.card_locker.cardlogo

import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import java.security.MessageDigest

/** Only a short merchant name is eligible; never pass a LoyaltyCard or its codes to this API. */
internal fun safeBrandQuery(raw: String): String? {
    if (raw.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }) return null
    val value = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
    val knownDottedBrand = value.lowercase(Locale.ROOT) in setOf("м.видео", "m.video")
    if (value.length !in 2..80 || value.none(Char::isLetter) ||
        value.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() } ||
        '@' in value || ':' in value || '/' in value || '\\' in value ||
        (!knownDottedBrand && Regex("""\bwww\.|[\p{L}\p{N}-]+\.[\p{L}]{2,}\b""", RegexOption.IGNORE_CASE).containsMatchIn(value)) ||
        Regex("""(?:\d[\s\-().]*){5,}""").containsMatchIn(value)
    ) return null
    if (value.any { !(it.isLetterOrDigit() || it.isWhitespace() || it in "&'’.-+()«»\"") }) return null
    return value.replace(Regex("\\s+"), " ")
}

internal fun brandKey(raw: String): String =
    Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        .replace('ё', 'е').filter(Char::isLetterOrDigit)

internal fun hashedBrand(raw: String): String =
    MessageDigest.getInstance("SHA-256").digest(brandKey(raw).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }

internal data class LogoSource(val imageUrl: String, val pageUrl: String, val license: String)

internal fun allowedHttpsUrl(url: String, host: String, pathPrefix: String): Boolean = try {
    val uri = URI(url)
    uri.scheme == "https" && uri.host == host && (uri.port == -1 || uri.port == 443) &&
        uri.userInfo == null && uri.fragment == null && uri.path.startsWith(pathPrefix)
} catch (_: Exception) { false }

// Wikimedia introduced a separate official thumbnail host in 2026.
internal fun allowedLogoImageUrl(url: String): Boolean =
    '?' !in url && (allowedHttpsUrl(url, "upload.wikimedia.org", "/wikipedia/commons/") ||
        allowedHttpsUrl(url, "thumb.wikimedia.org", "/wikipedia/commons/thumb/"))

internal object BrandLogoLookup {
    private const val WIKIDATA = "https://www.wikidata.org/w/api.php"
    private const val COMMONS = "https://commons.wikimedia.org/w/api.php"
    private val businessWords = listOf(
        "сеть", "магазин", "торгов", "рознич", "компани", "бренд", "ретейл", "ритейл",
        "супермаркет", "гипермаркет", "аптек", "банк", "ресторан", "заправ", "маркет",
        "retail", "chain", "store", "supermarket", "hypermarket", "company", "brand", "business",
        "bank", "restaurant", "pharmacy", "fuel station", "gas station", "marketplace"
    )
    private val entityId = Regex("^Q[0-9]+$")

    private fun url(base: String, vararg params: Pair<String, String>): String =
        base + "?" + params.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }

    internal fun exactMerchantIds(response: JSONObject, brand: String): Set<String> {
        val wanted = brandKey(brand)
        if (wanted.isEmpty()) return emptySet()
        val results = response.optJSONArray("search") ?: return emptySet()
        val ids = mutableSetOf<String>()
        for (index in 0 until results.length().coerceAtMost(12)) {
            val item = results.optJSONObject(index) ?: continue
            val id = item.optString("id")
            if (!entityId.matches(id)) continue
            val names = mutableListOf(item.optString("label"), item.optJSONObject("match")?.optString("text").orEmpty())
            item.optJSONArray("aliases")?.let { aliases ->
                for (i in 0 until aliases.length().coerceAtMost(24)) names += aliases.optString(i)
            }
            if (names.none { brandKey(it) == wanted }) continue
            val description = item.optString("description").lowercase(Locale.ROOT)
            if (businessWords.none(description::contains)) continue
            ids += id
        }
        return ids
    }

    /** Prefer preferred-rank logo. Ambiguity is a miss, never an arbitrary image. */
    internal fun logoFile(response: JSONObject, id: String): String? {
        val claims = response.optJSONObject("entities")?.optJSONObject(id)
            ?.optJSONObject("claims")?.optJSONArray("P154") ?: return null
        val files = mutableListOf<Pair<String, String>>()
        for (i in 0 until claims.length().coerceAtMost(32)) {
            val claim = claims.optJSONObject(i) ?: continue
            val rank = claim.optString("rank")
            if (rank !in setOf("normal", "preferred")) continue
            val snak = claim.optJSONObject("mainsnak") ?: continue
            if (snak.optString("snaktype") != "value") continue
            val file = snak.optJSONObject("datavalue")?.optString("value")?.takeIf {
                it.length in 5..200 && it.none(Char::isISOControl) && Regex("""\.(?:svg|png|jpe?g|webp)$""", RegexOption.IGNORE_CASE).containsMatchIn(it)
            } ?: continue
            files += rank to file
        }
        val preferred = files.filter { it.first == "preferred" }.ifEmpty { files }
        return preferred.map { it.second }.distinct().singleOrNull()
    }

    /** Only public-domain or CC0 logos. No fair-use images, guessing or unrelated image search. */
    internal fun commonsSource(response: JSONObject): LogoSource? {
        val pages = response.optJSONObject("query")?.optJSONObject("pages") ?: return null
        val ids = pages.keys().asSequence().toList()
        if (ids.size != 1) return null
        val info = pages.optJSONObject(ids.single())?.optJSONArray("imageinfo")?.optJSONObject(0) ?: return null
        val licence = info.optJSONObject("extmetadata")?.optJSONObject("LicenseShortName")
            ?.optString("value")?.trim() ?: return null
        if (licence.lowercase(Locale.ROOT) !in setOf("public domain", "cc0", "cc0 1.0", "public domain mark")) return null
        val image = info.optString("thumburl").ifEmpty { info.optString("url") }.substringBefore('?')
        val page = info.optString("descriptionurl")
        if (!allowedLogoImageUrl(image) ||
            !allowedHttpsUrl(page, "commons.wikimedia.org", "/wiki/File:")) return null
        return LogoSource(image, page, licence)
    }

    /** Fetch JSON only from fixed Wikimedia hosts via the injected bounded client. */
    internal fun find(raw: String, getJson: (String) -> JSONObject): LogoSource? {
        val brand = safeBrandQuery(raw) ?: return null
        val firstLanguage = if (brand.any { it in '\u0400'..'\u052f' }) "ru" else "en"
        val languages = listOf(firstLanguage, if (firstLanguage == "ru") "en" else "ru")
        var chosen: String? = null
        for (lang in languages) {
            val search = getJson(url(WIKIDATA, "action" to "wbsearchentities", "search" to brand,
                "language" to lang, "uselang" to lang, "limit" to "12", "type" to "item", "format" to "json"))
            val candidates = exactMerchantIds(search, brand)
            if (candidates.size > 1) return null
            if (candidates.size == 1) { chosen = candidates.single(); break }
        }
        val id = chosen ?: return null
        val entity = getJson(url(WIKIDATA, "action" to "wbgetentities", "ids" to id,
            "props" to "claims", "format" to "json"))
        val file = logoFile(entity, id) ?: return null
        return commonsSource(getJson(url(COMMONS, "action" to "query", "titles" to "File:$file",
            "prop" to "imageinfo", "iiprop" to "url|extmetadata", "iiurlwidth" to "256",
            "format" to "json", "redirects" to "1")))
    }
}
