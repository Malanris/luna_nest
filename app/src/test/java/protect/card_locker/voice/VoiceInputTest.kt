package protect.card_locker.voice

import org.junit.Assert.assertEquals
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
    @Test fun languageSelection() {
        assertEquals("ru", defaultVoiceLanguage("ru"))
        assertEquals("uk", defaultVoiceLanguage("uk"))
        assertEquals("en", defaultVoiceLanguage("fr"))
    }
}
