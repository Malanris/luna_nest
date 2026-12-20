package protect.card_locker.familyrecords.cards

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.zxing.*
import com.google.zxing.common.BitMatrix
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONObject
import protect.card_locker.CatimaBarcode
import protect.card_locker.LoyaltyCard
import protect.card_locker.R
import protect.card_locker.familyrecords.*
import kotlin.math.floor

private val formats = CatimaBarcode.barcodeFormats.filterNot { it == BarcodeFormat.QR_CODE }
internal data class SharedLoyaltyCard(val name: String = "", val code: String = "",
    val format: BarcodeFormat = BarcodeFormat.CODE_128, val qr: String = "",
    val encoding: String = "UTF-8", val qrFirst: Boolean = false, val qrEncoding: String = "UTF-8", val number: String = "") {
    fun payload() = JSONObject().put("name", name.trim()).put("code", code).put("format", format.name)
        .put("qr", qr).put("encoding", encoding).put("qr_first", qrFirst).put("qr_encoding", qrEncoding).put("number", number)
    fun matrix(isQr: Boolean): BitMatrix? = runCatching {
        val value = if (isQr) qr else code
        if (value.isBlank() || value.length > 2000) null
        else MultiFormatWriter().encode(value, if (isQr) BarcodeFormat.QR_CODE else format, 0, 0,
            mapOf(EncodeHintType.CHARACTER_SET to if (isQr) qrEncoding else encoding))
    }.getOrNull()
    fun allowed() = name.isNotBlank() && name.length <= 120 && (code.isNotBlank() || qr.isNotBlank() || number.isNotBlank()) &&
        !forbidden(code) && !forbidden(qr) && !forbidden(number) && number.length <= 250 && (code.isBlank() || matrix(false) != null) && (qr.isBlank() || matrix(true) != null)
    companion object {
        fun read(p: JSONObject) = SharedLoyaltyCard(p.optString("name").take(120), p.optString("code").take(2000),
            formats.firstOrNull { it.name == p.optString("format") } ?: BarcodeFormat.CODE_128,
            p.optString("qr").take(2000), p.optString("encoding", "UTF-8").take(40), p.optBoolean("qr_first"),
            p.optString("qr_encoding", "UTF-8").take(40), p.optString("number").take(250))
        fun copy(c: LoyaltyCard): SharedLoyaltyCard {
            val rawQr = c.qrValue().orEmpty()
            val staticQr = rawQr.takeUnless(::forbidden).orEmpty()
            val code = if (c.hasSeparateBarcode()) c.barcodeId?.takeIf { it.isNotEmpty() } ?: c.cardId.orEmpty() else ""
            val number = c.cardId.orEmpty().takeIf { it != rawQr }.orEmpty()
            return SharedLoyaltyCard(c.store.orEmpty(), code.takeUnless(::forbidden).orEmpty(),
                c.barcodeType?.format()?.takeIf { it in formats } ?: BarcodeFormat.CODE_128,
                staticQr, c.barcodeEncoding?.name() ?: "UTF-8", c.nestQrFirst && staticQr.isNotEmpty(),
                if (c.hasLegacyQr() && c.nestQr.isNullOrBlank()) c.barcodeEncoding?.name() ?: "UTF-8" else "UTF-8",
                number.takeUnless(::forbidden).orEmpty())
        }
        private fun forbidden(raw: String): Boolean {
            val value = raw.trim()
            if (listOf("ofqr.", "payto:", "bank:", "upi:", "https://qr.nspk.ru/").any { value.startsWith(it, true) }) return true
            val digits = value.filterNot { it == ' ' || it == '-' }
            return digits.length in 13..19 && digits.all { it in '0'..'9' } && digits.reversed().mapIndexed { i, c ->
                val n = c - '0'; if (i % 2 == 0) n else if (n > 4) 2 * n - 9 else 2 * n
            }.sum() % 10 == 0
        }
    }
}

@Composable
internal fun SharedCardsContent(records: List<FamilyRecord>, canWrite: Boolean,
    submit: (List<FamilyRecordWrite>, (Boolean) -> Unit) -> Unit) {
    val rows = records.filter { it.kind == FamilyRecordKind.CARD }
    var selected by remember { mutableStateOf<FamilyRecord?>(null) }
    var draft by remember { mutableStateOf<SharedLoyaltyCard?>(null) }
    var edit by remember { mutableStateOf<FamilyRecord?>(null) }
    var delete by remember { mutableStateOf<FamilyRecord?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { scan ->
        val target = draft
        val content = scan.contents?.takeIf { it.isNotBlank() && it.length <= 2000 }
        val format = runCatching { BarcodeFormat.valueOf(scan.formatName.orEmpty()) }.getOrNull()
        if (canWrite && target != null && content != null) {
            if (format == BarcodeFormat.QR_CODE) draft = target.copy(qr = content, qrEncoding = "UTF-8")
            else if (format in formats && format != null) draft = target.copy(code = content, format = format)
        }
    }
    val scanPrompt = stringResource(R.string.nest_family_scan)
    fun write(w: FamilyRecordWrite, finish: () -> Unit) {
        if (busy || !canWrite) return
        busy = true
        failed = false
        submit(listOf(w)) { ok -> busy = false; failed = !ok; if (ok) finish() }
    }
    Column(Modifier.fillMaxSize()) {
        if (canWrite) Row {
            TextButton(onClick = { edit = null; draft = SharedLoyaltyCard() }) { Text(stringResource(R.string.shared_cards_add)) }
        }
        if (failed) Text(stringResource(R.string.shared_cards_error), color = MaterialTheme.colorScheme.error)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (rows.isEmpty()) item { Text(stringResource(R.string.shared_cards_empty)) }
            items(rows.sortedBy { it.payload.optString("name") }, key = { it.id }) { row ->
                OutlinedButton(onClick = { selected = row }, modifier = Modifier.fillMaxWidth()) {
                    Text(row.payload.optString("name"), Modifier.weight(1f))
                    if (row.pending) Text(stringResource(R.string.shared_cards_pending))
                }
            }
        }
    }
    selected?.takeIf { draft == null && delete == null }?.let { row ->
        val fresh = rows.firstOrNull { it.id == row.id } ?: return@let
        val card = SharedLoyaltyCard.read(fresh.payload)
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(card.name) },
            text = { Column(Modifier.heightIn(max = 395.dp).verticalScroll(rememberScrollState())) {
                if (card.allowed()) {
                    if (card.number.isNotBlank()) Text(card.number)
                    if (card.code.isNotBlank() || card.qr.isNotBlank()) SharedCodes(card)
                } else Text(stringResource(R.string.shared_cards_invalid))
                if (canWrite && !fresh.pending) TextButton(onClick = { delete = fresh }) { Text(stringResource(R.string.shared_cards_delete)) }
            } },
            confirmButton = { if (canWrite && !fresh.pending) TextButton(onClick = { edit = fresh; draft = card }) {
                Text(stringResource(R.string.shared_cards_edit))
            } }, dismissButton = { TextButton(onClick = { selected = null }) { Text(stringResource(android.R.string.ok)) } })
    }
    draft?.takeIf { canWrite }?.let { card ->
        var menu by remember { mutableStateOf(false) }
        val valid = remember(card) { card.allowed() }
        AlertDialog(onDismissRequest = { if (!busy) draft = null }, title = { Text(stringResource(R.string.shared_cards_edit)) },
            text = { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.shared_cards_private))
                TextButton(enabled = !busy, onClick = { scanner.launch(ScanOptions().setPrompt(scanPrompt).setBeepEnabled(false)) }) {
                    Text(scanPrompt)
                }
                OutlinedTextField(card.name, { draft = card.copy(name = it.take(120)) }, label = { Text(stringResource(R.string.shared_cards_name)) })
                OutlinedTextField(card.number, { draft = card.copy(number = it.take(250)) }, label = { Text(stringResource(R.string.shared_cards_number)) })
                OutlinedTextField(card.code, { draft = card.copy(code = it.take(2000)) }, label = { Text(stringResource(R.string.shared_cards_barcode)) })
                Box {
                    TextButton(onClick = { menu = true }) { Text(CatimaBarcode.fromBarcode(card.format).prettyName()) }
                    DropdownMenu(menu, { menu = false }) { formats.forEach { f ->
                        DropdownMenuItem(text = { Text(CatimaBarcode.fromBarcode(f).prettyName()) }, onClick = { draft = card.copy(format = f); menu = false })
                    } }
                }
                OutlinedTextField(card.qr, { draft = card.copy(qr = it.take(2000)) }, label = { Text(stringResource(R.string.shared_cards_qr)) })
                if (card.qr.isNotBlank() && card.code.isNotBlank()) Row {
                    Checkbox(card.qrFirst, { draft = card.copy(qrFirst = it) }); Text(stringResource(R.string.shared_cards_qr_first))
                }
                if (valid) SharedCodes(card) else Text(stringResource(R.string.shared_cards_invalid))
            } }, confirmButton = { Button(enabled = valid && !busy, onClick = {
                val w = edit?.let { FamilyRecordWrite(FamilyRecordKind.CARD, card.payload(), it.id, it.version) }
                    ?: FamilyRecordWrite(FamilyRecordKind.CARD, card.payload())
                write(w) { draft = null; selected = null }
            }) { Text(stringResource(R.string.nest_shopping_save)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { draft = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
    delete?.takeIf { canWrite }?.let { row ->
        AlertDialog(onDismissRequest = { if (!busy) delete = null }, title = { Text(stringResource(R.string.shared_cards_delete)) },
            text = { Text(row.payload.optString("name")) },
            confirmButton = { Button(enabled = !busy, onClick = {
                write(FamilyRecordWrite(FamilyRecordKind.CARD, JSONObject(), row.id, row.version, true)) { delete = null; selected = null }
            }) { Text(stringResource(android.R.string.ok)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { delete = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
}

@Composable
private fun SharedCodes(card: SharedLoyaltyCard) {
    var qr by remember(card) { mutableStateOf(card.qr.isNotBlank() && (card.qrFirst || card.code.isBlank())) }
    if (card.code.isNotBlank() && card.qr.isNotBlank()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(!qr, { qr = false }, { Text(stringResource(R.string.shared_cards_barcode)) })
        FilterChip(qr, { qr = true }, { Text(stringResource(R.string.shared_cards_qr)) })
    }
    val m = remember(card, qr) { card.matrix(qr) } ?: return
    val linear = !qr && card.format !in setOf(BarcodeFormat.AZTEC, BarcodeFormat.DATA_MATRIX, BarcodeFormat.PDF_417)
    Canvas(Modifier.fillMaxWidth().height(if (linear) 100.dp else 235.dp)) {
        drawRect(Color.White)
        val x = size.width / (m.width + 16)
        val y = size.height / (m.height + 8)
        val w = if (linear) x else minOf(x, y)
        val unit = if (w >= 1f) floor(w) else w
        val h = if (linear) y else unit
        val left = (size.width - m.width * unit) / 2
        val top = (size.height - m.height * h) / 2
        for (r in 0 until m.height) for (c in 0 until m.width) if (m[c, r])
            drawRect(Color.Black, Offset(left + c * unit, top + r * h), Size(unit, h))
    }
    if (!qr) Text(card.code, style = MaterialTheme.typography.bodySmall)
}
