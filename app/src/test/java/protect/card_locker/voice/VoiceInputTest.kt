package protect.card_locker.voice

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VoiceInputTest {
    @Test fun unicodeAndWordBoundaries() {
        assertEquals("Купить молоко, хлеб.", decodeVoiceWords(
            """[{"text":"Купить"},{"text":"молоко"},{"text":",","join":true}]""" + "\n" +
            """[{"text":"хлеб"},{"text":".","join":true}]"""))
    }
    @Test fun silenceDoesNotCreateItem() { assertEquals("", decodeVoiceWords("[]\n\n[]")) }
    @Test fun packagedModelCanBePreparedWithoutNetwork() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (model, vad) = OfflineVoiceModel.prepare(context)
        assertEquals(38257705L, model.length())
        assertEquals(2204103L, vad.length())
        assertTrue(model.isFile && vad.isFile)
    }
    @Test fun languageSelection() {
        assertEquals("ru", defaultVoiceLanguage("ru"))
        assertEquals("uk", defaultVoiceLanguage("uk"))
        assertEquals("en", defaultVoiceLanguage("fr"))
    }
}
