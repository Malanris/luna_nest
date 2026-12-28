package protect.card_locker

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import protect.card_locker.nearby.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

@RunWith(RobolectricTestRunner::class)
class ServerNearbyPlacesTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val point = GeoPoint(55.0371, 82.9184)
    private fun header(region: String = "Catalog Test (Geofabrik)", source: String = "geofabrik",
                       license: String = "ODbL-1.0"): JSONObject =
        JSONObject().put("schema", 1).put("source", source).put("region", region)
            .put("license", license).put("attribution", "Test attribution")
            .put("bounds", JSONArray(listOf(55.0,82.87,55.08,82.99)))
            .put("generated_at","2026-12-28").put("source_release","2026-12")
    private fun gzip(header: JSONObject): ByteArray = ByteArrayOutputStream().use { out ->
        GZIPOutputStream(out).use { it.write(("$header\n" +
            """{"lat":55.037,"lon":82.9184,"names":["Пятёрочка","Pyaterochka"]}"""+"\n").toByteArray(Charsets.UTF_8)) }
        out.toByteArray()
    }
    private fun row(header: JSONObject, bytes: ByteArray = gzip(header)): JSONObject =
        JSONObject(header.toString()).put("city","Catalog Test")
            .put("id", OfflineNearbyPacks.idFor(header.getString("source"),header.getString("region"),header.getString("license")))
            .put("size_bytes",bytes.size)
            .put("sha256",MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) })
    private fun catalog(vararg rows: JSONObject): JSONObject = JSONObject().put("schema", 1).put("packs", JSONArray(rows.toList()))

    @Test fun catalogGroupsIndependentSourcesAndSuggestsLocationLocally() {
        val osm = row(header())
        val ovr = row(header("Catalog Test (Overture)", "overture", "CC0-1.0"))
        val packs = parseNearbyCatalog(catalog(osm,ovr))
        assertEquals(2,packs.size)
        assertNotEquals(packs[0].id,packs[1].id)
        assertEquals(setOf("Catalog Test"),suggestedNearbyCities(packs,point))
        assertTrue(suggestedNearbyCities(packs, GeoPoint(60.0,60.0)).isEmpty())
        assertTrue(suggestedNearbyCities(packs,null).isEmpty())
    }

    @Test fun catalogRejectsPathTraversalDuplicateOversizeAndWrongLicense() {
        assertThrows(Exception::class.java) { parseNearbyCatalog(catalog(row(header()).put("id","../bad"))) }
        assertThrows(Exception::class.java) { val pack=row(header()); parseNearbyCatalog(catalog(pack, pack)) }
        assertThrows(Exception::class.java) { parseNearbyCatalog(catalog(row(header()).put("size_bytes",33 * 1024 * 1024))) }
        assertThrows(Exception::class.java) { parseNearbyCatalog(catalog(row(header(license="Unknown")))) }
        assertThrows(Exception::class.java) { parseNearbyCatalog(catalog(row(header()).put("size_bytes",0.5))) }
    }

    @Test fun searchBodyContainsOnlyRoundedAreaAndRadius() {
        val body = nearbyServerSearchBody(point)
        assertEquals(setOf("lat","lon","radius_m"), body.keys().asSequence().toSet())
        assertEquals(55.04, body.getDouble("lat"), 0.00001)
        assertEquals(82.92, body.getDouble("lon"), 0.00001)
        assertEquals(3500,body.getInt("radius_m"))
        val response = JSONObject("""{"schema":1,"covered":true,"places":[{"lat":55.037,"lon":82.9184,"names":["Пятёрочка"]}],"attributions":["ODbL-1.0: © OpenStreetMap contributors"]}""")
        val result = parseNearbyServerResult(response)
        assertTrue(result.covered)
        assertEquals(1,matchNearbyCards(listOf(NearbyCard("id","Пятёрочка")),GeoFix(point,20f),result.places).size)
        assertThrows(Exception::class.java) { parseNearbyServerResult(response.put("attributions",JSONArray())) }
    }

    @Test fun validDownloadImportsAndTamperedDownloadCannotReplaceIt() {
        val header = header("Hash validation")
        val compressed = gzip(header)
        val pack = parseNearbyCatalog(catalog(row(header, compressed))).single()
        val path = File.createTempFile("verified-pack",".jsonl.gz",context.cacheDir)
        try {
            copyVerifiedPack(ByteArrayInputStream(compressed),path,pack)
            val installed = path.inputStream().use { OfflineNearbyPacks.importStream(context,it,pack) }
            assertEquals(pack.id,installed.id)
            assertTrue(pack.matches(installed))
            val bad = compressed.clone().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
            assertThrows(Exception::class.java) { copyVerifiedPack(ByteArrayInputStream(bad),path,pack) }
            assertThrows(Exception::class.java) { copyVerifiedPack(ByteArrayInputStream(compressed + byteArrayOf(1)),path,pack) }
            // Even verified bytes cannot be accepted for a different declared catalog entry.
            val wrongHeader = gzip(header("Different region"))
            assertThrows(Exception::class.java) { OfflineNearbyPacks.importStream(context,ByteArrayInputStream(wrongHeader),pack) }
            assertEquals(installed,OfflineNearbyPacks.list(context).single { it.id==pack.id })
        } finally { path.delete(); OfflineNearbyPacks.remove(context,pack.id) }
    }

    @Test fun moreThanTwelveIndependentPacksCanBeInstalled() {
        val installed = mutableListOf<OfflinePack>()
        try {
            repeat(13) {
                val h = header("Capacity Test $it")
                val bytes=gzip(h)
                val pack=parseNearbyCatalog(catalog(row(h,bytes))).single()
                installed += OfflineNearbyPacks.importStream(context,ByteArrayInputStream(bytes),pack)
            }
            assertEquals(13,OfflineNearbyPacks.list(context).count { it.id in installed.map(OfflinePack::id) })
        } finally { installed.forEach { OfflineNearbyPacks.remove(context,it.id) } }
    }
}
