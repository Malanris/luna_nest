package protect.card_locker.cardlogo

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.test.core.app.ApplicationProvider

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BrandLogoLookupTest {
    @Test fun validatesAndNormalizesBrandWithoutSensitiveValues() {
        assertEquals("Пятёрочка", safeBrandQuery(" Пятёрочка "))
        assertEquals("5Post", safeBrandQuery("5Post"))
        assertEquals("М.Видео", safeBrandQuery("М.Видео"))
        assertEquals("M.Video", safeBrandQuery("M.Video"))
        assertEquals(hashedBrand("Пятёрочка"), hashedBrand("пятерочка"))
        for (invalid in listOf("Shop 12345", "123456", "Shop 123-45", "user@example.test",
            "https://shop.test", "shop.example", "Shop\n123", "Shop\u200bName")) {
            assertNull(invalid, safeBrandQuery(invalid))
            assertNull(BrandLogoLookup.find(invalid) { error("Invalid title must not be sent") })
        }
    }

    @Test fun exactBusinessMatchAndNotUnrelatedNames() {
        val response = JSONObject("""{"search":[
            {"id":"Q1","label":"Пятерочка","description":"торговая сеть"},
            {"id":"Q2","label":"Пятёрочка","description":"фильм"},
            {"id":"Q3","label":"Пятёрочка плюс","description":"сеть магазинов"}]}""")
        assertEquals(setOf("Q1"), BrandLogoLookup.exactMerchantIds(response, "Пятёрочка"))
        assertTrue(BrandLogoLookup.exactMerchantIds(response, "Магнит").isEmpty())
    }

    @Test fun ambiguousMerchantStopsBeforeFetchingClaims() {
        var requests = 0
        assertNull(BrandLogoLookup.find("Test Shop") {
            requests++
            JSONObject("""{"search":[
                {"id":"Q1","label":"Test Shop","description":"store"},
                {"id":"Q2","label":"Test Shop","description":"retail chain"}]}""")
        })
        assertEquals(1, requests)
    }

    @Test fun logoUsesPreferredClaimAndRecognizedLicense() {
        val response = JSONObject("""{"entities":{"Q1":{"claims":{"P154":[
            {"rank":"normal","mainsnak":{"snaktype":"value","datavalue":{"value":"Old.png"}}},
            {"rank":"preferred","mainsnak":{"snaktype":"value","datavalue":{"value":"New.svg"}}}
        ]}}}}""")
        assertEquals("New.svg", BrandLogoLookup.logoFile(response, "Q1"))
        assertNotNull(BrandLogoLookup.commonsSource(commons("CC0")))
        val thumb = "https://thumb.wikimedia.org/wikipedia/commons/thumb/a/a0/Logo.svg/330px-Logo.svg.png"
        assertEquals(thumb, BrandLogoLookup.commonsSource(commons("Public domain", "$thumb?utm_source=commons.wikimedia.org"))?.imageUrl)
        assertFalse(allowedLogoImageUrl("$thumb?utm_source=commons.wikimedia.org"))
        assertFalse(allowedLogoImageUrl("https://thumb.wikimedia.org.unrelated.test/wikipedia/commons/thumb/a.png"))
        assertFalse(allowedLogoImageUrl("https://thumb.wikimedia.org/wikipedia/en/thumb/a.png"))
        assertNull(BrandLogoLookup.commonsSource(commons("CC BY-SA 4.0")))
        assertNull(BrandLogoLookup.commonsSource(commons("Public domain", "https://unrelated.test/a.png")))
        assertFalse(allowedHttpsUrl("https://upload.wikimedia.org.unrelated.test/wikipedia/commons/logo.png",
            "upload.wikimedia.org", "/wikipedia/commons/"))
        assertFalse(allowedHttpsUrl("http://upload.wikimedia.org/wikipedia/commons/logo.png",
            "upload.wikimedia.org", "/wikipedia/commons/"))
    }

    @Test fun optOutAndCacheBounds() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        BrandLogos.setEnabled(context, false)
        assertFalse(BrandLogos.enabled(context))
        assertNull(BrandLogos.cachedBitmap(context, "Test Shop"))
        assertNull(BrandLogos.sourcePage(context, "Test Shop"))
        assertFalse(BrandLogos.validUntil(1000, 999))
        assertTrue(BrandLogos.validUntil(1000, 2000))
        assertFalse(BrandLogos.validUntil(1000, 1000000000))
        assertNull(BrandLogos.decodeThumbnail(ByteArray(1024 * 1024 + 1)))
        assertNull(BrandLogos.decodeThumbnail(byteArrayOf(0, 1, 2)))
    }

    private fun commons(license: String, image: String = "https://upload.wikimedia.org/wikipedia/commons/a/a0/Logo.png") =
        JSONObject("""{"query":{"pages":{"1":{"imageinfo":[{
          "thumburl":"$image","descriptionurl":"https://commons.wikimedia.org/wiki/File:Logo.png",
          "extmetadata":{"LicenseShortName":{"value":"$license"}}}
        ]}}}}""")
}
