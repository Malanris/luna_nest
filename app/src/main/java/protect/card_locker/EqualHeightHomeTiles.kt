package protect.card_locker

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp

internal data class HomeTileGrid(
    val widths: List<Int>,
    val gap: Int,
    val rows: Int,
    val tileHeight: Int
) {
    val height: Int get() = rows * tileHeight + (rows - 1).coerceAtLeast(0) * gap

    fun x(column: Int): Int = widths.take(column).sum() + column * gap
    fun y(row: Int): Int = row * (tileHeight + gap)
}

internal fun measureHomeTiles(
    width: Int,
    columns: Int,
    spacing: Int,
    count: Int,
    intrinsicHeight: (index: Int, width: Int) -> Int
): HomeTileGrid {
    val gap = if (columns > 1) spacing.coerceAtMost(width / (columns - 1)) else spacing
    val available = width - gap * (columns - 1)
    val widths = List(columns) { column -> available / columns + if (column < available % columns) 1 else 0 }
    val height = (0 until count).maxOfOrNull { intrinsicHeight(it, widths[it % columns]) } ?: 0
    return HomeTileGrid(widths, gap, (count + columns - 1) / columns, height)
}

/** All tiles share the intrinsic height needed by the tallest card at its actual column width. */
@Composable
internal fun EqualHeightHomeTiles(
    columns: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val width = constraints.maxWidth
        val grid = measureHomeTiles(width, columns, 12.dp.roundToPx(), measurables.size) { index, tileWidth ->
            measurables[index].minIntrinsicHeight(tileWidth)
        }
        val tiles = measurables.mapIndexed { index, tile ->
            tile.measure(Constraints.fixed(grid.widths[index % columns], grid.tileHeight))
        }
        layout(width, constraints.constrainHeight(grid.height)) {
            tiles.forEachIndexed { index, tile ->
                tile.placeRelative(grid.x(index % columns), grid.y(index / columns))
            }
        }
    }
}
