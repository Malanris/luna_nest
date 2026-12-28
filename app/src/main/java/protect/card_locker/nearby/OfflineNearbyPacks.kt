package protect.card_locker.nearby

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.math.*

internal data class OfflinePack(
    val id: String, val source: String, val region: String, val generatedAt: String,
    val license: String, val attribution: String, val south: Double, val west: Double,
    val north: Double, val east: Double, val count: Int,
    val sourceRelease: String = "", val sourceUrl: String = "",
) {
    fun contains(point: GeoPoint): Boolean =
        point.latitude in south..north && point.longitude in west..east
}
internal data class OfflineResult(val places: List<NearbyPlace>, val packs: List<OfflinePack>)

/** Imported public POIs only, no card information or history. Pack import is atomic and bounded. */
internal object OfflineNearbyPacks {
    private const val MAX_COMPRESSED = 32L * 1024 * 1024
    private const val MAX_RAW = 128L * 1024 * 1024
    private const val MAX_LINE = 8192
    private const val MAX_ROWS = 250_000
    private const val MAX_PACKS = 128
    private const val MAX_STORAGE = 512L * 1024 * 1024
    private const val MAX_NEARBY = 20_000
    private val lock = Any()

    private fun directory(context: Context) = File(context.noBackupFilesDir, "nearby-public-poi-v1").apply { mkdirs() }
    private fun dbFile(context: Context, id: String): File {
        require(id.matches(Regex("[a-f0-9]{64}")))
        return File(directory(context), "$id.sqlite")
    }
    private fun openRead(file: File) = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
    internal fun idFor(source: String, region: String, license: String) = MessageDigest.getInstance("SHA-256")
        .digest("$source\u0000$region\u0000$license".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun text(obj: JSONObject, field: String, max: Int): String {
        val raw = obj.get(field) as? String ?: error("invalid text")
        require(raw.isNotBlank() && raw.length <= max && raw.none { it.isISOControl() })
        return raw
    }
    private fun number(obj: JSONObject, field: String): Double {
        val raw = (obj.get(field) as? Number)?.toDouble() ?: error("invalid coordinate")
        require(raw.isFinite())
        return raw
    }
    private fun header(json: JSONObject): OfflinePack {
        require(json.get("schema") == 1)
        val source = text(json, "source", 16)
        val region = text(json, "region", 120)
        val date = text(json, "generated_at", 80)
        val license = text(json, "license", 80)
        val attribution = text(json, "attribution", 1000)
        require(
            source == "geofabrik" && license == "ODbL-1.0" ||
                source == "overture" && license in setOf("CDLA-Permissive-2.0", "CC0-1.0")
        )
        val bounds = json.getJSONArray("bounds")
        require(bounds.length() == 4)
        val b = (0..3).map { (bounds.get(it) as? Number)?.toDouble() ?: error("invalid bounds") }
        require(GeoPoint(b[0], b[1]).valid && GeoPoint(b[2], b[3]).valid && b[0] < b[2] && b[1] < b[3])
        return OfflinePack(idFor(source, region, license), source, region, date, license, attribution,
            b[0], b[1], b[2], b[3], 0,
            if (json.has("source_release")) text(json, "source_release", 100) else "",
            if (json.has("source_url")) text(json, "source_url", 1000) else "")
    }
    private fun parsePlace(json: JSONObject, pack: OfflinePack): NearbyPlace {
        val point = GeoPoint(number(json, "lat"), number(json, "lon"))
        require(point.valid && pack.contains(point))
        val names = json.getJSONArray("names")
        require(names.length() in 1..6)
        val list = (0 until names.length()).map {
            val value = names.get(it) as? String ?: error("invalid name")
            require(value.isNotBlank() && value.length <= 160 && value.none(Char::isISOControl))
            value.trim()
        }.distinct()
        return NearbyPlace(point, list)
    }

    private class Limited(input: InputStream, private val max: Long) : FilterInputStream(input) {
        private var count = 0L
        private fun accept(n: Int): Int {
            if (n > 0) { count += n; require(count <= max) }
            return n
        }
        override fun read(): Int {
            val value = `in`.read()
            if (value >= 0) accept(1)
            return value
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int = accept(`in`.read(b, off, len))
    }
    private fun line(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte < 0 && out.size() == 0) return null
            if (byte < 0 || byte == 10) break
            require(out.size() < MAX_LINE)
            out.write(byte)
        }
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(out.toByteArray())).toString().removeSuffix("\r")
    }

    private fun readMeta(db: SQLiteDatabase, id: String): OfflinePack {
        db.rawQuery("SELECT source,region,generated_at,license,attribution,south,west,north,east,count,source_release,source_url FROM metadata", null).use { c ->
            check(c.moveToFirst())
            return OfflinePack(id,c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),
                c.getDouble(5),c.getDouble(6),c.getDouble(7),c.getDouble(8),c.getInt(9),c.getString(10),c.getString(11))
        }
    }
    private fun listLocked(context: Context): List<OfflinePack> = directory(context).listFiles().orEmpty()
        .filter { it.name.matches(Regex("[a-f0-9]{64}\\.sqlite")) }
        .mapNotNull { file -> runCatching { openRead(file).use { readMeta(it, file.nameWithoutExtension) } }.getOrNull() }
        .sortedWith(compareBy<OfflinePack> { it.region }.thenBy { it.source }.thenBy { it.license })

    fun list(context: Context): List<OfflinePack> = synchronized(lock) { listLocked(context) }
    fun remove(context: Context, id: String): Boolean = synchronized(lock) { dbFile(context, id).delete() }

    fun importUri(context: Context, uri: Uri): OfflinePack =
        requireNotNull(context.contentResolver.openInputStream(uri)).use { importStream(context, it) }

    internal fun importStream(
        context: Context, raw: InputStream, expected: ServerNearbyPack? = null,
        checkActive: () -> Unit = {},
    ): OfflinePack = synchronized(lock) {
        BufferedInputStream(Limited(GZIPInputStream(Limited(raw, MAX_COMPRESSED)), MAX_RAW)).use { input ->
            val meta = header(JSONObject(requireNotNull(line(input))))
            require(expected == null || expected.matches(meta)) { "catalog metadata mismatch" }
            checkActive()
            val target = dbFile(context, meta.id)
            require(target.exists() || listLocked(context).size < MAX_PACKS)
            val temp = File.createTempFile("pack-", ".tmp", directory(context))
            try {
                var count = 0
                SQLiteDatabase.openOrCreateDatabase(temp, null).use { db ->
                    db.beginTransaction()
                    try {
                        db.execSQL("CREATE TABLE metadata(source TEXT,region TEXT,generated_at TEXT,license TEXT,attribution TEXT,south REAL,west REAL,north REAL,east REAL,count INTEGER,source_release TEXT,source_url TEXT)")
                        db.execSQL("CREATE TABLE places(lat REAL NOT NULL,lon REAL NOT NULL,names TEXT NOT NULL)")
                        db.compileStatement("INSERT INTO places(lat,lon,names) VALUES(?,?,?)").use { stmt ->
                            while (true) {
                                checkActive()
                                val row = line(input) ?: break
                                require(row.isNotBlank() && count < MAX_ROWS)
                                val place = parsePlace(JSONObject(row), meta)
                                stmt.bindDouble(1, place.point.latitude)
                                stmt.bindDouble(2, place.point.longitude)
                                stmt.bindString(3, org.json.JSONArray(place.names).toString())
                                stmt.executeInsert()
                                count++
                            }
                        }
                        require(count > 0)
                        db.execSQL("CREATE INDEX places_lat_lon ON places(lat,lon)")
                        db.execSQL("INSERT INTO metadata VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", arrayOf<Any>(meta.source,meta.region,
                            meta.generatedAt,meta.license,meta.attribution,meta.south,meta.west,meta.north,meta.east,count,meta.sourceRelease,meta.sourceUrl))
                        db.setTransactionSuccessful()
                    } finally { db.endTransaction() }
                }
                checkActive()
                val existingBytes = directory(context).listFiles().orEmpty()
                    .filter { it != target && it.name.matches(Regex("[a-f0-9]{64}\\.sqlite")) }
                    .sumOf { it.length() }
                require(existingBytes + temp.length() <= MAX_STORAGE) { "offline storage limit reached" }
                // POSIX rename replaces an old file atomically on Android's app-private filesystem.
                check(temp.renameTo(target)) { "pack replacement failed" }
                meta.copy(count = count)
            } finally { temp.delete() }
        }
    }

    /** Bounding box prefilter, then exact radius on-device. Null means no pack covers the current fix. */
    fun query(context: Context, point: GeoPoint): OfflineResult? = synchronized(lock) {
        val packs = listLocked(context).filter { it.contains(point) }
        if (packs.isEmpty()) return@synchronized null
        val radius = 2000.0
        val latDelta = radius / 111_000.0
        val lonDelta = (latDelta / cos(Math.toRadians(point.latitude)).coerceAtLeast(0.001)).coerceAtMost(180.0)
        val minLon = point.longitude - lonDelta
        val maxLon = point.longitude + lonDelta
        val result = mutableListOf<NearbyPlace>()
        val used = mutableListOf<OfflinePack>()
        for (pack in packs) {
            if (result.size >= MAX_NEARBY) break
            // Dateline-aware query. Values are bound, never interpolated.
            val (clause,args) = when {
                minLon < -180 -> "(lon>=? OR lon<=?)" to listOf(minLon+360,maxLon)
                maxLon > 180 -> "(lon>=? OR lon<=?)" to listOf(minLon,maxLon-360)
                else -> "lon BETWEEN ? AND ?" to listOf(minLon,maxLon)
            }
            runCatching {
                val rows = mutableListOf<NearbyPlace>()
                openRead(dbFile(context,pack.id)).use { db ->
                    val params = (listOf(point.latitude-latDelta,point.latitude+latDelta) + args)
                        .map(Double::toString) + (MAX_NEARBY-result.size).toString()
                    db.rawQuery("SELECT lat,lon,names FROM places WHERE lat BETWEEN ? AND ? AND $clause LIMIT ?",
                        params.toTypedArray()).use { c ->
                        while(c.moveToNext()) {
                            val p = GeoPoint(c.getDouble(0),c.getDouble(1))
                            if (distanceMeters(point,p)>radius) continue
                            val names=org.json.JSONArray(c.getString(2))
                            rows += NearbyPlace(p,(0 until names.length()).map { names.getString(it) })
                        }
                    }
                }
                result.addAll(rows)
                used.add(pack)
            }
        }
        if (used.isEmpty()) null else OfflineResult(result.distinct(),used)
    }
}
