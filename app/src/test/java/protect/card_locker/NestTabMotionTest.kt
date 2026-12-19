package protect.card_locker

import org.junit.Assert.assertEquals
import org.junit.Test

class NestTabMotionTest {
    @Test
    fun everyPairFollowsTabOrderInBothLayoutDirections() {
        for (from in 0..4) for (to in 0..4) {
            val expected = when {
                to > from -> 1
                to < from -> -1
                else -> 0
            }
            assertEquals("LTR: $from → $to", expected, nestSlideDirection(from, to, false, false))
            assertEquals("RTL: $from → $to", -expected, nestSlideDirection(from, to, true, false))
        }
    }

    @Test
    fun noMotionMeansNoTranslationOnAnyPair() {
        for (from in 0..4) for (to in 0..4) for (rtl in listOf(false, true)) {
            assertEquals(0, nestSlideDirection(from, to, rtl, true))
        }
    }
}
