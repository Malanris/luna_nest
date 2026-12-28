package protect.card_locker

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import protect.card_locker.nearby.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

@RunWith(RobolectricTestRunner::class)
class OfflineNearbyPacksTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val point = GeoPoint(55.0371, 82.9184)
    private fun sample(source: String = "geofabrik", license: String = "ODbL-1.0", region: String = "Test",
                       rows: String = """{"lat":55.037,"lon":82.9184,"names":["Пятёрочка","Pyaterochka"]}
{"lat":55.039,"lon":82.9184,"names":["Магнит Косметик"]}
{"lat":55.075,"lon":82.9184,"names":["Дальняя сеть"]}"""): ByteArrayInputStream {
        val content = """{"schema":1,"source":"$source","region":"$region","generated_at":"2026-12-28","license":"$license","attribution":"Open source POIs","bounds":[55.0,82.87,55.08,82.99]}
$rows
"""
        val output=ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(content.toByteArray(Charsets.UTF_8)) }
        return ByteArrayInputStream(output.toByteArray())
    }

    @Test fun importQueryAndNearestCardWorkWithoutNetwork() {
        val pack = OfflineNearbyPacks.importStream(context, sample())
        try {
            assertEquals(3, pack.count)
            assertEquals(pack, OfflineNearbyPacks.list(context).single { it.id==pack.id })
            val result = requireNotNull(OfflineNearbyPacks.query(context, point))
            assertEquals(2, result.places.size)
            val suggestions = matchNearbyCards(listOf(NearbyCard("1","Пятёрочка"), NearbyCard("2","Магнит")), GeoFix(point,20f),result.places)
            assertEquals(listOf("1"), suggestions.map { it.card.id })
            assertNull(OfflineNearbyPacks.query(context, GeoPoint(56.0,83.0)))
        } finally { assertTrue(OfflineNearbyPacks.remove(context,pack.id)) }
    }

    @Test fun invalidReplacementPreservesOldPack() {
        val first=OfflineNearbyPacks.importStream(context,sample(region="Replacement"))
        try {
            assertThrows(Exception::class.java) {
                OfflineNearbyPacks.importStream(context,sample(region="Replacement",rows="""{"lat":999,"lon":82.9184,"names":["Bad"]}"""))
            }
            assertEquals(first,OfflineNearbyPacks.list(context).single { it.id==first.id })
        } finally { OfflineNearbyPacks.remove(context,first.id) }
    }

    @Test fun twoSourcesKeptSeparateAndReplacementTargetsOnlyOwnPack() {
        val osm=OfflineNearbyPacks.importStream(context,sample(region="Dual"))
        val overture=OfflineNearbyPacks.importStream(context,sample("overture","CDLA-Permissive-2.0","Dual"))
        try {
            assertNotEquals(osm.id,overture.id)
            assertEquals(setOf(osm.id,overture.id),OfflineNearbyPacks.query(context,point)!!.packs.map{it.id}.toSet())
            val replaced=OfflineNearbyPacks.importStream(context,sample(region="Dual",rows="""{"lat":55.037,"lon":82.918,"names":["New store"]}"""))
            assertEquals(osm.id,replaced.id)
            assertEquals(1,replaced.count)
            assertTrue(OfflineNearbyPacks.remove(context,osm.id))
            assertEquals(overture.id,OfflineNearbyPacks.query(context,point)!!.packs.single().id)
        } finally { OfflineNearbyPacks.remove(context,osm.id); OfflineNearbyPacks.remove(context,overture.id) }
    }

    @Test fun badHeaderAndOutOfBoundsRejected() {
        assertThrows(Exception::class.java) { OfflineNearbyPacks.importStream(context, sample("overture","Unknown")) }
        assertThrows(Exception::class.java) { OfflineNearbyPacks.importStream(context, sample(rows="""{"lat":54.9,"lon":82.918,"names":["Out"]}""")) }
        assertThrows(Exception::class.java) { OfflineNearbyPacks.importStream(context, ByteArrayInputStream("not gzip".toByteArray())) }
    }
}
