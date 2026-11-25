package com.yusuaois.stillalive.core.ui.widget

import androidx.compose.foundation.Canvas
import com.yusuaois.stillalive.core.model.widget.WidgetOptions
import com.yusuaois.stillalive.core.model.text.LocalizedText
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.yusuaois.stillalive.core.model.data.Bucket
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.widget.DisplayUnits
import com.yusuaois.stillalive.core.ui.R
import com.yusuaois.stillalive.core.ui.format.DateFormats
import com.yusuaois.stillalive.core.ui.format.ValueFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val AXIS_BAND = 18.dp
private val VALUE_BAND = 16.dp

private class ChartText(val measurer: TextMeasurer, val muted: TextStyle, val strong: TextStyle)

@Composable
private fun chartText(): ChartText {
    val measurer = rememberTextMeasurer()
    val muted = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val strong = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
    return ChartText(measurer, muted, strong)
}

/** One bucketed series as columns (`bar` preset), optionally with a trend line, an average line and event markers. */
@Composable
internal fun BarChart(data: WidgetData.Series, options: WidgetOptions, zone: ZoneId, modifier: Modifier = Modifier) {
    val colors = chartColors()
    val text = chartText()
    val locale = LocalConfiguration.current.locales[0]
    val line = data.lines.first()
    val canonicalMax = line.buckets.maxOfOrNull { it.value ?: 0.0 } ?: 0.0
    val unit = options.unit ?: ValueFormat.axisUnit(data.unit, canonicalMax)
    val values = line.buckets.map { b -> b.value?.let { DisplayUnits.toDisplay(it, data.unit, unit) } }
    val extras = chartExtras(data, options, unit, values)
    val axisMax = ValueFormat.niceAxisMax(maxOf(values.maxOfOrNull { it ?: 0.0 } ?: 0.0, extras.max))
    val labels = line.buckets.map { bucketLabel(it.start, data.bucket, zone, locale) }
    val formatted = line.buckets.map { ValueFormat.formatIn(it.value, data.unit, unit, zone, locale) }
    val description = labels.zip(formatted).joinToString("; ") { (l, v) -> "$l: $v" } + extras.description(data, zone)
    val axisColor = MaterialTheme.colorScheme.outlineVariant
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Column(modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(168.dp).semantics { contentDescription = description }) {
            val plot = plotArea(text, axisMax, unit, locale, axisColor, colors)
            val n = values.size
            if (n == 0) return@Canvas
            val slot = plot.width / n
            val barWidth = minOf(24.dp.toPx(), slot * 0.62f)
            values.forEachIndexed { i, v ->
                if (v == null || v <= 0.0) return@forEachIndexed
                val cx = plot.left + slot * (i + 0.5f)
                val top = plot.y(v)
                drawPath(columnPath(cx - barWidth / 2, top, cx + barWidth / 2, plot.bottom, 4.dp.toPx()), colors.series[0])
            }
            drawExtras(extras, plot, colors, muted, text) { f -> plot.left + slot * f }
            xLabels(text, labels, plot) { i -> plot.left + slot * (i + 0.5f) }
            val last = values.indexOfLast { it != null }
            if (last >= 0) {
                val layout = text.measurer.measure(formatted[last], text.strong)
                val cx = plot.left + slot * (last + 0.5f)
                val x = (cx - layout.size.width / 2f).coerceIn(plot.left, size.width - layout.size.width)
                val y = (plot.y(values[last]!!) - layout.size.height - 2.dp.toPx()).coerceAtLeast(0f)
                drawText(layout, topLeft = Offset(x, y))
            }
        }
        ExtrasLegend(extras, data, line.name, LegendMark.BAR)
    }
}

/** Up to three bucketed series as lines on one axis (`line` preset); a legend from two series or with extras on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LineChart(data: WidgetData.Series, options: WidgetOptions, zone: ZoneId, surface: Color, modifier: Modifier = Modifier) {
    val colors = chartColors()
    val text = chartText()
    val locale = LocalConfiguration.current.locales[0]
    val language = locale.toLanguageTag()
    val maxCanonical = data.lines.maxOfOrNull { l -> l.buckets.maxOfOrNull { it.value ?: 0.0 } ?: 0.0 } ?: 0.0
    val unit = options.unit ?: ValueFormat.axisUnit(data.unit, maxCanonical)
    val series = data.lines.map { l -> l.buckets.map { b -> b.value?.let { DisplayUnits.toDisplay(it, data.unit, unit) } } }
    val extras = chartExtras(data, options, unit, series.first())
    val axisMax = ValueFormat.niceAxisMax(maxOf(series.maxOfOrNull { s -> s.maxOfOrNull { it ?: 0.0 } ?: 0.0 } ?: 0.0, extras.max))
    val labels = data.lines.first().buckets.map { bucketLabel(it.start, data.bucket, zone, locale) }
    val description = data.lines.joinToString(". ") { l ->
        l.name.resolve(language) + ": " + l.buckets.joinToString("; ") { b ->
            bucketLabel(b.start, data.bucket, zone, locale) + " " + ValueFormat.formatIn(b.value, data.unit, unit, zone, locale)
        }
    } + extras.description(data, zone)
    val axisColor = MaterialTheme.colorScheme.outlineVariant
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Column(modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(168.dp).semantics { contentDescription = description }) {
            val plot = plotArea(text, axisMax, unit, locale, axisColor, colors)
            val n = labels.size
            if (n == 0) return@Canvas
            fun x(i: Int) = if (n == 1) plot.left + plot.width / 2 else plot.left + plot.width * i / (n - 1)
            // Fractional bucket position (bucket i spans i..i+1) mapped to the point axis (point i at the bucket's middle).
            fun xf(f: Float) = if (n == 1) plot.left + plot.width / 2 else plot.left + plot.width * (f - 0.5f).coerceIn(0f, n - 1f) / (n - 1)
            series.forEachIndexed { s, values ->
                val color = colors.forSlot(s)
                val path = Path()
                var open = false
                values.forEachIndexed { i, v ->
                    if (v == null) {
                        open = false
                    } else if (!open) {
                        path.moveTo(x(i), plot.y(v)); open = true
                    } else {
                        path.lineTo(x(i), plot.y(v))
                    }
                }
                drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                val last = values.indexOfLast { it != null }
                if (last >= 0) {
                    val center = Offset(x(last), plot.y(values[last]!!))
                    drawCircle(surface, radius = 6.dp.toPx(), center = center)
                    drawCircle(color, radius = 4.dp.toPx(), center = center)
                }
            }
            drawExtras(extras, plot, colors, muted, text, ::xf)
            xLabels(text, labels, plot, ::x)
            if (series.size == 1) {
                val values = series.first()
                val last = values.indexOfLast { it != null }
                if (last >= 0) {
                    val layout = text.measurer.measure(ValueFormat.formatIn(data.lines.first().buckets[last].value, data.unit, unit, zone, locale), text.strong)
                    val x = (x(last) - layout.size.width / 2f).coerceIn(plot.left, size.width - layout.size.width)
                    val y = (plot.y(values[last]!!) - layout.size.height - 6.dp.toPx()).coerceAtLeast(0f)
                    drawText(layout, topLeft = Offset(x, y))
                }
            }
        }
        if (data.lines.size > 1) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                data.lines.forEachIndexed { i, l -> LegendItem(LegendMark.LINE, colors.forSlot(i), l.name.resolve(language)) }
            }
        }
        ExtrasLegend(extras, data, data.lines.first().name, if (data.lines.size > 1) null else LegendMark.LINE)
    }
}

/** What a chart draws on top of its series: trend line, average line, event markers (display units). */
private class ChartExtras(
    val trend: List<Double?>?,
    val trendWindow: Int?,
    val average: Double?,
    val averageText: String?,
    val markers: List<Float>,
) {
    val max: Double get() = maxOf(trend?.maxOfOrNull { it ?: 0.0 } ?: 0.0, average ?: 0.0)
    val any: Boolean get() = trend != null || average != null || markers.isNotEmpty()

    fun description(data: WidgetData.Series, zone: ZoneId): String = buildString {
        if (averageText != null) append(". Ø $averageText")
        if (data.markers.isNotEmpty()) append(". " + data.markers.joinToString(", ") { ValueFormat.clockTime(it, zone) })
    }
}

@Composable
private fun chartExtras(data: WidgetData.Series, options: WidgetOptions, unit: String?, values: List<Double?>): ChartExtras {
    val locale = LocalConfiguration.current.locales[0]
    val buckets = data.lines.first().buckets
    val average = if (options.averageLine) SeriesMath.completeMean(buckets, data.now) else null
    return ChartExtras(
        trend = options.movingAverage?.let { SeriesMath.movingAverage(values, it) },
        trendWindow = options.movingAverage,
        average = average?.let { DisplayUnits.toDisplay(it, data.unit, unit) },
        averageText = average?.let { ValueFormat.formatIn(it, data.unit, unit, locale = locale) },
        markers = data.markers.mapNotNull { SeriesMath.position(it, buckets) },
    )
}

private fun DrawScope.drawExtras(extras: ChartExtras, plot: Plot, colors: ChartColors, muted: Color, text: ChartText, x: (Float) -> Float) {
    extras.markers.forEach { f ->
        val mx = x(f)
        drawLine(colors.forSlot(2).copy(alpha = 0.55f), Offset(mx, plot.top), Offset(mx, plot.bottom), strokeWidth = 1.dp.toPx())
        drawCircle(colors.forSlot(2), radius = 3.dp.toPx(), center = Offset(mx, plot.top))
    }
    extras.average?.let { avg ->
        val y = plot.y(avg)
        drawLine(muted, Offset(plot.left, y), Offset(plot.right, y), strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
        extras.averageText?.let { label ->
            val layout = text.measurer.measure("Ø $label", text.muted)
            drawText(layout, topLeft = Offset(plot.right - layout.size.width, (y - layout.size.height - 1.dp.toPx()).coerceAtLeast(0f)))
        }
    }
    extras.trend?.let { trend ->
        val path = Path()
        trend.forEachIndexed { i, v ->
            val px = x(i + 0.5f)
            val py = plot.y(v ?: 0.0)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        drawPath(path, colors.forSlot(1), style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private enum class LegendMark { BAR, LINE, DASH, MARKER }

@Composable
private fun LegendItem(mark: LegendMark, color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(width = 14.dp, height = 10.dp)) {
            val mid = size.height / 2
            when (mark) {
                LegendMark.BAR -> drawRoundRect(color, cornerRadius = CornerRadius(2.dp.toPx()))
                LegendMark.LINE -> drawLine(color, Offset(0f, mid), Offset(size.width, mid), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                LegendMark.DASH -> drawLine(color, Offset(0f, mid), Offset(size.width, mid), strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 2.dp.toPx())))
                LegendMark.MARKER -> {
                    drawLine(color.copy(alpha = 0.55f), Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), strokeWidth = 1.dp.toPx())
                    drawCircle(color, radius = 3.dp.toPx(), center = Offset(size.width / 2, 3.dp.toPx()))
                }
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Legend of the extras; with extras the series itself is named too ([seriesMark] null = already in the legend). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtrasLegend(extras: ChartExtras, data: WidgetData.Series, seriesName: LocalizedText, seriesMark: LegendMark?) {
    if (!extras.any) return
    val colors = chartColors()
    val locale = LocalConfiguration.current.locales[0]
    val language = locale.toLanguageTag()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
        if (seriesMark != null) LegendItem(seriesMark, colors.series[0], seriesName.resolve(language))
        extras.trendWindow?.let { n ->
            val window = if (data.bucket == Bucket.DAY) pluralStringResource(R.plurals.widget_days, n, n) else ValueFormat.duration(n * bucketMs(data.bucket), locale)
            LegendItem(LegendMark.LINE, colors.forSlot(1), stringResource(R.string.widget_moving_average, window))
        }
        if (extras.average != null) LegendItem(LegendMark.DASH, MaterialTheme.colorScheme.onSurfaceVariant, stringResource(R.string.widget_average_complete))
        if (extras.markers.isNotEmpty()) {
            LegendItem(LegendMark.MARKER, colors.forSlot(2), data.markerLabel?.resolve(language) ?: stringResource(R.string.widget_markers))
        }
    }
}

private fun bucketMs(bucket: Bucket): Long = when (bucket) {
    Bucket.MINUTE -> 60_000L
    Bucket.HALF_HOUR -> 1_800_000L
    Bucket.HOUR -> 3_600_000L
    Bucket.DAY -> 86_400_000L
}

/** Today's state timeline (`timeline` preset) with a legend of the total time per value. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TimelineChart(d: WidgetData.Timeline, zone: ZoneId, modifier: Modifier = Modifier) {
    val colors = chartColors()
    val text = chartText()
    val locale = LocalConfiguration.current.locales[0]
    val language = locale.toLanguageTag()
    val spanEnd = maxOf(d.to, d.from)
    val firstData = d.segments.minOfOrNull { maxOf(it.start, d.from) } ?: spanEnd
    val axisFrom = ValueFormat.floorHour(minOf(firstData, spanEnd), zone)
    val axisTo = maxOf(ValueFormat.ceilHour(spanEnd, zone), axisFrom + HOUR)
    val blocks = d.segments.mapNotNull { s ->
        val start = maxOf(s.start, d.from, axisFrom)
        val end = minOf(s.endOr(d.now), spanEnd)
        if (end > start) TimelineBlock(s.value, start, end) else null
    }
    val legend = timelineLegend(d.descriptor, blocks, stringResource(R.string.widget_other), language)
    val description = legend.joinToString("; ") { "${it.label}: ${ValueFormat.duration(it.totalMs, locale)}" }.ifEmpty { stringResource(R.string.widget_no_data) }

    Column(modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(28.dp + AXIS_BAND).semantics { contentDescription = description }) {
            val barHeight = 28.dp.toPx()
            val span = (axisTo - axisFrom).toFloat()
            fun x(t: Long) = (t - axisFrom) / span * size.width
            val track = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, barHeight, CornerRadius(4.dp.toPx()))) }
            drawPath(track, colors.track)
            clipPath(track) {
                val gap = 1.dp.toPx()
                blocks.forEach { b ->
                    var left = x(b.start)
                    var right = x(b.end)
                    if (right - left > 6 * gap) { left += gap; right -= gap }
                    val color = colors.forSlot(stateSlot(d.descriptor, b.value))
                    val size = Size(maxOf(right - left, 0.5f), barHeight)
                    if (stateHatched(d.descriptor, b.value)) hatched(color, Offset(left, 0f), size) else drawRect(color, topLeft = Offset(left, 0f), size = size)
                }
            }
            val hours = ((axisTo - axisFrom) / HOUR).toInt()
            val sample = text.measurer.measure("00:00", text.muted)
            val every = ValueFormat.labelEvery(hours + 1, sample.size.width.toFloat(), size.width)
            for (h in 0..hours step every) {
                val t = axisFrom + h * HOUR
                val layout = text.measurer.measure(ValueFormat.clockTime(t, zone), text.muted)
                val lx = (x(t) - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width)
                drawText(layout, topLeft = Offset(lx, barHeight + 3.dp.toPx()))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            legend.forEach { entry ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val color = colors.forSlot(entry.slot)
                    Canvas(Modifier.size(10.dp)) {
                        if (entry.hatched) hatched(color, Offset.Zero, size) else drawRoundRect(color, cornerRadius = CornerRadius(2.dp.toPx()))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "${entry.label} ${ValueFormat.duration(entry.totalMs, locale)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Horizontal meter: the fill carries the state, the track is a lighter step of the same colour. */
@Composable
internal fun Meter(fraction: Float, fill: Color, modifier: Modifier = Modifier, height: Dp = 10.dp) {
    Canvas(modifier.fillMaxWidth().height(height)) {
        val radius = CornerRadius(size.height / 2)
        drawRoundRect(fill.copy(alpha = 0.22f), cornerRadius = radius)
        val f = fraction.coerceIn(0f, 1f)
        if (f > 0f) drawRoundRect(fill, size = Size(maxOf(size.height, size.width * f), size.height), cornerRadius = radius)
    }
}

internal data class TimelineBlock(val value: String, val start: Long, val end: Long)

internal data class LegendEntry(val label: String, val slot: Int, val totalMs: Long, val hatched: Boolean = false)

/** A light fill of [color] with diagonal stripes of it: a presumed value ([stateHatched]). */
internal fun DrawScope.hatched(color: Color, topLeft: Offset, size: Size) {
    drawRect(color.copy(alpha = 0.3f), topLeft = topLeft, size = size)
    clipRect(topLeft.x, topLeft.y, topLeft.x + size.width, topLeft.y + size.height) {
        val step = 5.dp.toPx()
        var x = topLeft.x - size.height
        while (x < topLeft.x + size.width) {
            drawLine(color, Offset(x, topLeft.y + size.height), Offset(x + size.height, topLeft.y), strokeWidth = 1.5.dp.toPx())
            x += step
        }
    }
}

/** Totals per value in descriptor order; values beyond the three colour slots are folded into "Other". */
internal fun timelineLegend(descriptor: StateDescriptor?, blocks: List<TimelineBlock>, other: String, language: String): List<LegendEntry> {
    val totals = blocks.groupBy { it.value }.mapValues { (_, list) -> list.sumOf { it.end - it.start } }
    val order = descriptor?.values?.map { it.id }.orEmpty()
    val entries = mutableListOf<LegendEntry>()
    var otherTotal = 0L
    (order + (totals.keys - order.toSet())).forEach { value ->
        val total = totals[value] ?: return@forEach
        val slot = stateSlot(descriptor, value)
        val hintedNeutral = descriptor?.values?.firstOrNull { it.id == value }?.colorHint == "neutral"
        if (slot == NEUTRAL && !hintedNeutral) {
            otherTotal += total
        } else {
            entries += LegendEntry(descriptor?.values?.firstOrNull { it.id == value }?.label?.resolve(language) ?: value, slot, total, stateHatched(descriptor, value))
        }
    }
    if (otherTotal > 0) entries += LegendEntry(other, NEUTRAL, otherTotal)
    return entries
}

private class Plot(val left: Float, val top: Float, val right: Float, val bottom: Float, val axisMax: Double) {
    val width get() = right - left
    fun y(v: Double): Float = bottom - (v / axisMax * (bottom - top)).toFloat().coerceIn(0f, bottom - top)
}

/** Gridlines at 0, ½ and the full axis with tick labels on the left; the top tick names the unit. */
private fun DrawScope.plotArea(text: ChartText, axisMax: Double, unit: String?, locale: Locale, axisColor: Color, colors: ChartColors): Plot {
    val ticks = listOf(0.0, axisMax / 2, axisMax)
    val tickTexts = ticks.mapIndexed { i, v -> if (i == 2 && unit != null && unit != "count" && unit != "steps") ValueFormat.withUnit(ValueFormat.tick(v, locale), unit, locale) else ValueFormat.tick(v, locale) }
    val layouts = tickTexts.map { text.measurer.measure(it, text.muted) }
    val left = layouts.maxOf { it.size.width } + 6.dp.toPx()
    val plot = Plot(left, VALUE_BAND.toPx(), size.width, size.height - AXIS_BAND.toPx(), axisMax)
    ticks.forEachIndexed { i, v ->
        val y = plot.y(v)
        drawLine(if (i == 0) axisColor else colors.gridline, Offset(plot.left, y), Offset(plot.right, y), strokeWidth = 1.dp.toPx())
        drawText(layouts[i], topLeft = Offset(0f, (y - layouts[i].size.height / 2f).coerceIn(0f, size.height - layouts[i].size.height)))
    }
    return plot
}

/** x labels, thinned out so they never collide; the last (current) period is always labelled. */
private fun DrawScope.xLabels(text: ChartText, labels: List<String>, plot: Plot, x: (Int) -> Float) {
    if (labels.isEmpty()) return
    val widest = labels.maxOf { text.measurer.measure(it, text.muted).size.width }.toFloat()
    val every = ValueFormat.labelEvery(labels.size, widest, plot.width)
    labels.forEachIndexed { i, label ->
        if ((labels.size - 1 - i) % every != 0) return@forEachIndexed
        val layout = text.measurer.measure(label, text.muted)
        val lx = (x(i) - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width)
        drawText(layout, topLeft = Offset(lx, plot.bottom + 3.dp.toPx()))
    }
}

/** A column with 4 dp rounded data end and a square baseline. */
private fun columnPath(left: Float, top: Float, right: Float, bottom: Float, radius: Float): Path {
    val r = CornerRadius(minOf(radius, (right - left) / 2, bottom - top))
    return Path().apply {
        addRoundRect(RoundRect(left, top, right, bottom, topLeftCornerRadius = r, topRightCornerRadius = r, bottomRightCornerRadius = CornerRadius.Zero, bottomLeftCornerRadius = CornerRadius.Zero))
    }
}

internal fun bucketLabel(start: Long, bucket: Bucket, zone: ZoneId, locale: Locale): String {
    val t = Instant.ofEpochMilli(start).atZone(zone)
    return when (bucket) {
        Bucket.DAY -> t.format(DateFormats.weekday(locale))
        Bucket.HOUR -> t.format(DateTimeFormatter.ofPattern("HH", locale))
        Bucket.MINUTE, Bucket.HALF_HOUR -> t.format(DateTimeFormatter.ofPattern("HH:mm", locale))
    }
}

private const val HOUR = 3_600_000L
