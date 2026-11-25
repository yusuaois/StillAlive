package com.yusuaois.stillalive.core.ui.layout

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Lays out buttons or chips in rows of equal-width cells: the widest item decides how many fit per row (at most
 * [maxPerRow]), items are spread evenly over the rows and the last row never holds a single item.
 */
@Composable
fun EqualWidthRows(
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    maxPerRow: Int = 4,
    content: @Composable () -> Unit,
) {
    Layout(content, modifier) { measurables, constraints ->
        if (measurables.isEmpty()) return@Layout layout(constraints.minWidth, 0) {}
        val gap = spacing.roundToPx()
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else measurables.sumOf { it.maxIntrinsicWidth(Constraints.Infinity) } + gap * (measurables.size - 1)
        val widest = measurables.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }
        val layout = rowLayout(measurables.size, widest, width, gap, maxPerRow)
        val cell = layout.cellWidth
        val placeables = measurables.map { it.measure(Constraints(minWidth = cell, maxWidth = cell)) }
        val rows = placeables.chunked(layout.perRow)
        val heights = rows.map { row -> row.maxOf { it.height } }
        val height = heights.sum() + gap * (rows.size - 1)
        layout(width, height) {
            var y = 0
            rows.forEachIndexed { r, row ->
                row.forEachIndexed { i, p -> p.placeRelative(i * (cell + gap), y + (heights[r] - p.height) / 2) }
                y += heights[r] + gap
            }
        }
    }
}

/** How many cells per row and how wide (px). */
data class RowLayout(val perRow: Int, val cellWidth: Int)

/** Computes the [RowLayout] for [count] items whose widest is [widest] px in [width] px with [gap] px spacing. */
fun rowLayout(count: Int, widest: Int, width: Int, gap: Int, maxPerRow: Int): RowLayout {
    var fit = count.coerceAtMost(maxPerRow).coerceAtLeast(1)
    while (fit > 1 && widest > (width - gap * (fit - 1)) / fit) fit--
    val perRow = (fit downTo 1).map { p ->
        val rows = (count + p - 1) / p
        (count + rows - 1) / rows
    }.first { per -> per == 1 || count <= per || count % per != 1 }
    return RowLayout(perRow, ((width - gap * (perRow - 1)) / perRow).coerceAtLeast(0))
}

/** A chip's label centred in its cell (a chip in [EqualWidthRows] is wider than its text). */
@Composable
fun ChipLabel(text: String) {
    Text(text, textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.fillMaxWidth())
}
