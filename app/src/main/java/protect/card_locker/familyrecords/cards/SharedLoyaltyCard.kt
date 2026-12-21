package protect.card_locker.familyrecords.cards

import com.google.zxing.*
import com.google.zxing.common.BitMatrix
import org.json.JSONObject
import protect.card_locker.CatimaBarcode
import protect.card_locker.LoyaltyCard

private const val MAX_QR_LENGTH = 2953
private val formats = CatimaBarcode.barcodeFormats.filterNot { it == BarcodeFormat.QR_CODE }
internal data class SharedLoyaltyCard(val name: String = "", val code: String = "",
    val format: BarcodeFormat = BarcodeFormat.CODE_128, val qr: String = "",
    val encoding: String = "UTF-8", val qrFirst: Boolean = false, val qrEncoding: String = "UTF-8", val number: String = "") {
    fun payload() = JSONObject().put("name", name.trim()).put("code", code).put("format", format.name)
        .put("qr", qr).put("encoding", encoding).put("qr_first", qrFirst).put("qr_encoding", qrEncoding).put("number", number)
    fun matrix(isQr: Boolean): BitMatrix? = runCatching {
        val value = if (isQr) qr else code
        if ((if (isQr) value.isEmpty() else value.isBlank()) ||
            value.length > (if (isQr) MAX_QR_LENGTH else 2000)) null
        else MultiFormatWriter().encode(value, if (isQr) BarcodeFormat.QR_CODE else format, 0, 0,
            mapOf(EncodeHintType.CHARACTER_SET to if (isQr) qrEncoding else encoding))
    }.getOrNull()
    // QR payloads are opaque and user-supplied. Keep structural checks but never infer their purpose.
    fun allowed() =
        name.isNotBlank() && name.length <= 120 && (code.isNotBlank() || qr.isNotEmpty() || number.isNotBlank()) &&
            !forbiddenNonQrValue(code) && !forbiddenNonQrValue(number) &&
            number.length <= 250 && code.length <= 2000 && qr.length <= MAX_QR_LENGTH &&
            (code.isBlank() || matrix(false) != null) && (qr.isEmpty() || matrix(true) != null)
    fun toLoyaltyCard() = LoyaltyCard().also {
        it.setStore(name)
        it.setCardId(number)
        it.setBarcodeId(code.takeUnless(String::isEmpty))
        it.setBarcodeType(if (code.isEmpty()) null else CatimaBarcode.fromBarcode(format))
        it.setBarcodeEncoding(charsetOrUtf8(encoding))
        it.nestQr = qr.takeUnless(String::isEmpty)
        it.nestQrFirst = qrFirst && qr.isNotEmpty()
    }

    companion object {
        fun fromEditor(c: LoyaltyCard, original: SharedLoyaltyCard?, copiedQr: SharedLoyaltyCard? = null): SharedLoyaltyCard {
            val qr = c.qrValue().orEmpty()
            val code = if (c.hasSeparateBarcode()) c.barcodeId?.takeUnless(String::isEmpty) ?: c.cardId else ""
            return SharedLoyaltyCard(c.store.trim(), code,
                c.barcodeType?.format()?.takeIf { it in formats } ?: BarcodeFormat.CODE_128,
                qr, c.barcodeEncoding.name(), c.nestQrFirst && qr.isNotEmpty(),
                sequenceOf(original, copiedQr).filterNotNull().firstOrNull { it.qr == qr }?.qrEncoding ?: "UTF-8", c.cardId)
        }

        fun charsetOrUtf8(name: String): java.nio.charset.Charset =
            runCatching { java.nio.charset.Charset.forName(name) }.getOrDefault(Charsets.UTF_8)

        fun read(p: JSONObject) = SharedLoyaltyCard(p.optString("name").take(120), p.optString("code").take(2000),
            formats.firstOrNull { it.name == p.optString("format") } ?: BarcodeFormat.CODE_128,
            (p.opt("qr") as? String)?.takeIf { it.length <= MAX_QR_LENGTH }.orEmpty(),
            p.optString("encoding", "UTF-8").take(40), p.optBoolean("qr_first"),
            p.optString("qr_encoding", "UTF-8").take(40), p.optString("number").take(250))
        fun copy(c: LoyaltyCard): SharedLoyaltyCard {
            val rawQr = c.qrValue().orEmpty()
            val code = if (c.hasSeparateBarcode()) c.barcodeId?.takeIf { it.isNotEmpty() } ?: c.cardId.orEmpty() else ""
            val number = c.cardId.orEmpty().takeIf { it != rawQr }.orEmpty()
            val result = SharedLoyaltyCard(c.store.orEmpty(), code.takeUnless(::forbiddenNonQrValue).orEmpty(),
                c.barcodeType?.format()?.takeIf { it in formats } ?: BarcodeFormat.CODE_128,
                rawQr, c.barcodeEncoding?.name() ?: "UTF-8", c.nestQrFirst && rawQr.isNotEmpty(),
                if (c.hasLegacyQr() && c.nestQr.isNullOrEmpty()) c.barcodeEncoding?.name() ?: "UTF-8" else "UTF-8",
                number.takeUnless(::forbiddenNonQrValue).orEmpty())
            return if (rawQr.isNotEmpty() && result.matrix(true) == null)
                result.copy(qr = "", qrFirst = false) else result
        }

        // Preserve the pre-existing restrictions on the separate number and barcode fields only.
        private fun forbiddenNonQrValue(raw: String) =
            listOf("ofqr.", "payto:", "bank:", "upi:", "https://qr.nspk.ru/")
                .any { raw.trim().startsWith(it, true) } || looksLikeProtectedNumber(raw)

        private fun looksLikeProtectedNumber(raw: String): Boolean {
            val digits = raw.trim().filterNot { it == ' ' || it == '-' }
            return digits.length in 13..19 && digits.all { it in '0'..'9' } && digits.reversed().mapIndexed { i, c ->
                val n = c - '0'; if (i % 2 == 0) n else if (n > 4) 2 * n - 9 else 2 * n
            }.sum() % 10 == 0
        }
    }
}


/** Match the exact barcode and its format as well as the shop, never just a display name. */
internal fun matchingLocalQr(target: SharedLoyaltyCard, localCards: Sequence<SharedLoyaltyCard>): SharedLoyaltyCard? {
    if (target.code.isBlank() || target.qr.isNotEmpty()) return null
    val matches = localCards.filter {
        it.name.trim().equals(target.name.trim(), ignoreCase = true) && it.code == target.code &&
            it.format == target.format && it.qr.isNotEmpty() &&
            target.copy(qr = it.qr, qrEncoding = it.qrEncoding).allowed()
    }.distinctBy { it.qr to it.qrEncoding }.take(2).toList()
    return matches.singleOrNull()
}
