package com.yusuaois.stillalive.ui.home

/**
 * The spans the dashboard grid lays out, in the user's order: a half-width card without a half-width neighbour in its
 * row is stretched to the full width, so no row stays half empty; two adjacent half-width cards still share a row.
 */
fun packedSpans(spans: List<Int>, columns: Int = 2): List<Int> {
    val out = ArrayList<Int>(spans.size)
    var column = 0
    for ((i, requested) in spans.withIndex()) {
        val span = requested.coerceIn(1, columns)
        val nextFits = spans.getOrNull(i + 1)?.let { column + span + it.coerceIn(1, columns) <= columns } == true
        val packed = if (span < columns && column == 0 && !nextFits) columns else span
        out += packed
        column = (column + packed) % columns
    }
    return out
}

/**
 * The rows of the dashboard: indices of the cards in each row, from [packedSpans] — one full-width card or two
 * half-width ones. Two cards in a row are drawn at the same height (the taller one's).
 */
fun packedRows(spans: List<Int>, columns: Int = 2): List<List<Int>> {
    val packed = packedSpans(spans, columns)
    val rows = ArrayList<List<Int>>()
    var row = ArrayList<Int>()
    var used = 0
    for ((i, span) in packed.withIndex()) {
        row += i
        used += span
        if (used >= columns) {
            rows += row
            row = ArrayList()
            used = 0
        }
    }
    if (row.isNotEmpty()) rows += row
    return rows
}
