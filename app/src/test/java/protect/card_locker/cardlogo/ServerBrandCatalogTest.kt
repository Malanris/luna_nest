package protect.card_locker.cardlogo

import android.app.Application
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ServerBrandCatalogTest {
    private fun entry(id: String = "shop", brand: String = "Пятёрочка") =
        JSONObject().put("id", id).put("brand", brand)
            .put("aliases", JSONArray(listOf("Pyaterochka")))
            .put("sha256", "0".repeat(64)).put("size_bytes", 100)
            .put("mime", "image/png").put("license", "PD-textlogo")
            .put("attribution", "Commons contributor")
            .put("source_url", "https://commons.wikimedia.org/wiki/File:Logo.png")

    private fun parse(vararg entries: JSONObject) = ServerBrandCatalog.parseManifest(
        JSONObject().put("schema", 1).put("logos", JSONArray(entries.toList())).toString().toByteArray())

    @Test fun exactLocalAliasesAndAmbiguities() {
        val catalog = parse(entry())
        assertEquals("shop", catalog.match(" пятерочка ")?.id)
        assertEquals("shop", catalog.match("PYATEROCHKA")?.id)
        assertNull(catalog.match("Пятёрочка плюс"))
        assertNull(catalog.match("123456789"))
        assertNull(parse(entry(), entry("other")).match("Пятёрочка"))
    }

    @Test fun rejectsUnsafeMetadata() {
        val invalid = listOf(
            entry("../bad"), entry().put("size_bytes", 70000),
            entry().put("sha256", "not-a-hash"), entry().put("license", "All rights reserved"),
            entry().put("source_url", "https://commons.wikimedia.org.evil.test/wiki/File:logo.png"),
            entry().put("source_url", "https://commons.wikimedia.org/wiki/File:Logo.png?secret=x"),
            entry().put("mime", "image/svg+xml"), entry().put("kind", "generic")
        )
        invalid.forEach { assertTrue(runCatching { parse(it) }.isFailure) }
        val generic = entry().put("kind", "generic").put("license", "CC0-1.0")
            .put("source_url", "https://github.com/Malanris/luna_nest")
        assertEquals("generic", parse(generic).match("Пятёрочка")?.kind)
        assertTrue(runCatching { parse(entry(), entry()) }.isFailure)
    }

    @Test fun operatorImageDoesNotPretendToHaveVerifiedRights() {
        val operator = entry().put("kind", "operator_provided")
            .put("license", "User-provided (not verified)").put("source_url", "")
            .put("attribution", "Supplied by server owner")
        assertEquals("operator_provided", parse(operator).logos.single().kind)
        assertEquals("", parse(operator).logos.single().sourceUrl)
        assertTrue(runCatching { parse(JSONObject(operator.toString()).put("source_url", "https://example.test/")) }.isFailure)
        assertTrue(runCatching { parse(JSONObject(operator.toString()).put("license", "PD-textlogo")) }.isFailure)
        assertTrue(runCatching { parse(JSONObject(operator.toString()).put("kind", "merchant_mark")) }.isFailure)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pngMustMatchDigestAndDimensions() {
        val bytes = ByteArrayOutputStream().use {
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
        val logo = parse(entry().put("sha256", logoSha256(bytes)).put("size_bytes", bytes.size)).logos.single()
        assertNotNull(ServerBrandCatalog.verifiedImage(bytes, logo))
        assertNull(ServerBrandCatalog.verifiedImage(bytes, logo.copy(sha256 = "0".repeat(64))))
        assertNull(ServerBrandCatalog.verifiedImage(bytes, logo.copy(sizeBytes = bytes.size + 1)))
    }

    @Test fun familyManualOverridesScopeIncludesServerAccountFamilyAndCard() {
        val key = FamilyLogoOverrides.key("https://a.example", "account", "family", "card")
        assertEquals(key, FamilyLogoOverrides.key("https://a.example", "account", "family", "card"))
        assertNotEquals(key, FamilyLogoOverrides.key("https://b.example", "account", "family", "card"))
        assertNotEquals(key, FamilyLogoOverrides.key("https://a.example", "other", "family", "card"))
        assertNotEquals(key, FamilyLogoOverrides.key("https://a.example", "account", "other", "card"))
        assertNotEquals(key, FamilyLogoOverrides.key("https://a.example", "account", "family", "other"))
    }
}
