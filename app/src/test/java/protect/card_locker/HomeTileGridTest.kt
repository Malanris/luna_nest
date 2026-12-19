package protect.card_locker

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeTileGridTest {
    @Test
    fun compactGridMatchesTallestWrappingTileInBothRows() {
        // Odd width exercises pixel distribution as well as a multiline caption.
        val grid = measureHomeTiles(width = 321, columns = 2, spacing = 12, count = 4) { tile, width ->
            if (tile == 2 && width < 160) 184 else 126
        }
        assertEquals(listOf(155, 154), grid.widths)
        assertEquals(184, grid.tileHeight)
        assertEquals(2, grid.rows)
        assertEquals(167, grid.x(1))
        assertEquals(196, grid.y(1))
        assertEquals(380, grid.height)
    }

    @Test
    fun wideGridKeepsFourTilesSideBySideWithExactGaps() {
        val grid = measureHomeTiles(width = 663, columns = 4, spacing = 12, count = 4) { tile, _ ->
            listOf(128, 132, 140, 136)[tile]
        }
        assertEquals(listOf(157, 157, 157, 156), grid.widths)
        assertEquals(140, grid.tileHeight)
        assertEquals(1, grid.rows)
        assertEquals(507, grid.x(3))
        assertEquals(140, grid.height)
        assertEquals(663, grid.x(3) + grid.widths[3])
    }
}
