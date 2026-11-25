package com.yusuaois.stillalive.core.ui.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.yusuaois.stillalive.core.model.data.StateDescriptor

/**
 * Fixed colours of data marks, independent of dynamic colour, so an entity keeps its colour everywhere. [series] holds
 * three categorical slots; [neutral] is for "unknown" and values beyond the third slot.
 */
@Immutable
data class ChartColors(
    val series: List<Color>,
    val neutral: Color,
    val gridline: Color,
    val track: Color,
    val warning: Color,
    val goodText: Color,
)

object ChartPalettes {
    val Light = ChartColors(
        series = listOf(Color(0xFF2A78D6), Color(0xFFEB6834), Color(0xFF1BAF7A)),
        neutral = Color(0xFFC3C2B7),
        gridline = Color(0xFFE1E0D9),
        track = Color(0xFFEDEDE8),
        warning = Color(0xFFFAB219),
        goodText = Color(0xFF006300),
    )

    val Dark = ChartColors(
        series = listOf(Color(0xFF3987E5), Color(0xFFD95926), Color(0xFF199E70)),
        neutral = Color(0xFF52514E),
        gridline = Color(0xFF2C2C2A),
        track = Color(0xFF262624),
        warning = Color(0xFFFAB219),
        goodText = Color(0xFF0CA30C),
    )
}

/** The palette matching the current theme's surface. */
@Composable
fun chartColors(): ChartColors = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) ChartPalettes.Dark else ChartPalettes.Light

/** Colour key of a state value: a categorical slot (0–2) or neutral (-1). A hint "1h" … "3h" is slot 1–3, hatched. */
fun stateSlot(descriptor: StateDescriptor?, value: String?): Int {
    if (value == null || descriptor == null) return NEUTRAL
    val hint = descriptor.values.firstOrNull { it.id == value }?.colorHint
    hint?.removeSuffix("h")?.toIntOrNull()?.let { return if (it in 1..3) it - 1 else NEUTRAL }
    if (hint == "neutral") return NEUTRAL
    val coloured = descriptor.values.filter { it.colorHint != "neutral" }.map { it.id }
    val index = coloured.indexOf(value)
    return if (index in 0..2) index else NEUTRAL
}

fun ChartColors.forSlot(slot: Int): Color = series.getOrNull(slot) ?: neutral

/**
 * True for a value drawn hatched (presumed rather than measured, e.g. "presumed sitting" while the phone lies on the
 * desk): its colour hint is a slot with the suffix `h`.
 */
fun stateHatched(descriptor: StateDescriptor?, value: String?): Boolean =
    value != null && descriptor?.values?.firstOrNull { it.id == value }?.colorHint?.let { it.length == 2 && it.endsWith("h") } == true

const val NEUTRAL = -1
