package protect.card_locker.cardlogo

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class FamilyLogoDraftTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val card = UUID.randomUUID().toString()
    private val key = FamilyLogoOverrides.key("https://example.test", "editor", "family", card)
    private val other = FamilyLogoOverrides.key("https://example.test", "other", "family", card)

    private fun waitFor(condition: () -> Boolean) {
        val start = System.nanoTime()
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() - start < 5_000_000_000L) { "worker callback timed out" }
            Thread.sleep(5)
        }
    }

    private fun image(color: Int): Uri {
        val file = File.createTempFile("test-icon", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        return Uri.fromFile(file)
    }

    private fun draft(): FamilyLogoDraft = FamilyLogoDraft().also {
        it.bind(context, key)
        waitFor { !it.current.busy }
    }

    private fun commit(draft: FamilyLogoDraft) {
        var result: Boolean? = null
        FamilyLogoDraft.commit(context, key, draft.current.change) { result = it }
        waitFor { result != null }
        assertEquals(true, result)
    }

    private fun savedColor() = FamilyLogoOverrides.bitmap(context, key)?.getPixel(0, 0)

    @Test fun addingImageIsPreviewOnlyAndDiscardWritesNothing() {
        val pending = draft()
        pending.select(context, image(Color.RED))
        waitFor { !pending.current.busy }
        assertEquals(Color.RED, pending.current.bitmap?.getPixel(0, 0))
        assertTrue(pending.current.change is FamilyLogoDraft.Change.Replace)
        assertNull(savedColor())
        // A newly opened editor sees the committed state, not the abandoned draft.
        assertNull(draft().current.bitmap)
        assertNull(FamilyLogoOverrides.bitmap(context, other))
    }

    @Test fun saveReplaceAndRemoveApplyOnlyOnSuccessfulCommit() {
        val first = draft()
        first.select(context, image(Color.RED))
        waitFor { !first.current.busy }
        commit(first)
        assertEquals(Color.RED, savedColor())
        assertNull(FamilyLogoOverrides.bitmap(context, other))

        val edit = draft()
        assertEquals(Color.RED, edit.current.bitmap?.getPixel(0, 0))
        edit.select(context, image(Color.BLUE))
        waitFor { !edit.current.busy }
        assertEquals(Color.BLUE, edit.current.bitmap?.getPixel(0, 0))
        assertEquals(Color.RED, savedColor())
        commit(edit)
        assertEquals(Color.BLUE, savedColor())

        val remove = draft()
        remove.remove()
        assertNull(remove.current.bitmap)
        assertEquals(Color.BLUE, savedColor())
        commit(remove)
        assertNull(savedColor())
        assertNull(draft().current.bitmap)
    }

    @Test fun badImageDoesNotErasePendingChoiceAndCancellingReplacementKeepsOriginal() {
        val new = draft()
        new.select(context, image(Color.GREEN))
        waitFor { !new.current.busy }
        commit(new)

        val edit = draft()
        edit.select(context, image(Color.BLUE))
        waitFor { !edit.current.busy }
        val invalid = File.createTempFile("test-bad-icon", ".png", context.cacheDir).apply { writeText("not an image") }
        edit.select(context, Uri.fromFile(invalid))
        waitFor { !edit.current.busy }
        assertTrue(edit.current.error)
        assertEquals(Color.BLUE, edit.current.bitmap?.getPixel(0, 0))
        // No commit: replacement is abandoned, no server or device mutation occurred.
        assertEquals(Color.GREEN, savedColor())
    }
}
