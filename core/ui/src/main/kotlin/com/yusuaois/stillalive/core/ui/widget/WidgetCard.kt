package com.yusuaois.stillalive.core.ui.widget

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yusuaois.stillalive.core.model.data.FieldType
import com.yusuaois.stillalive.core.model.widget.Better
import com.yusuaois.stillalive.core.model.widget.CompareTo
import com.yusuaois.stillalive.core.model.widget.ParsedWidget
import com.yusuaois.stillalive.core.model.widget.WidgetButton
import com.yusuaois.stillalive.core.model.widget.WidgetOptions
import com.yusuaois.stillalive.core.ui.R
import com.yusuaois.stillalive.core.ui.format.ValueFormat
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/** What a dashboard card shows. */
sealed interface WidgetBody {
    /** The spec failed validation: an error card, never a crash. */
    data class Invalid(val errors: List<String>) : WidgetBody

    /** The owner is not running (disabled, failed, needs a permission). */
    data class Unavailable(val message: String) : WidgetBody

    data class Live(val widget: ParsedWidget, val state: WidgetState) : WidgetBody
}

/**
 * A dashboard card: title, optional [controls] (edit mode) and the preset's body. [onAction] receives button presses;
 * [onDay] receives the day a `day_summary` should show, as an offset from today.
 */
@Composable
fun WidgetCard(
    title: String,
    body: WidgetBody,
    zone: ZoneId,
    modifier: Modifier = Modifier,
    onAction: (WidgetButton) -> Unit = {},
    onDay: (Int) -> Unit = {},
    controls: (@Composable RowScope.() -> Unit)? = null,
) {
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    Card(modifier = modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (controls != null) {
                Row(horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth(), content = controls)
            }
            when (body) {
                is WidgetBody.Invalid -> InvalidBody(body.errors)
                is WidgetBody.Unavailable -> Text(body.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                is WidgetBody.Live -> LiveBody(body.widget, body.state, zone, surface, onAction, onDay)
            }
        }
    }
}

@Composable
private fun InvalidBody(errors: List<String>) {
    Column(Modifier.testTag("widget_invalid"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        IconLabel(Icons.Filled.Warning, stringResource(R.string.widget_invalid), MaterialTheme.colorScheme.error)
        errors.take(6).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun LiveBody(widget: ParsedWidget, state: WidgetState, zone: ZoneId, surface: Color, onAction: (WidgetButton) -> Unit, onDay: (Int) -> Unit) {
    when (state) {
        WidgetState.Loading -> Box(Modifier.fillMaxWidth().height(40.dp))
        is WidgetState.Failed -> Text(
            stringResource(R.string.widget_failed, state.message), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("widget_failed"),
        )
        is WidgetState.Ready -> when (val d = state.data) {
            is WidgetData.Status -> StatusBody(d, widget.options)
            is WidgetData.Kpi -> KpiBody(d, widget.options, zone)
            is WidgetData.Progress -> ProgressBody(d, widget.options, zone)
            is WidgetData.Series ->
                if (widget.spec.preset == "bar") BarChart(d, widget.options, zone) else LineChart(d, widget.options, zone, surface)
            is WidgetData.Timeline -> TimelineChart(d, zone)
            is WidgetData.Countdown -> CountdownBody(d, zone)
            is WidgetData.EventList -> ListBody(d, widget.options, zone, onAction)
            is WidgetData.Actions -> ActionsBody(d, onAction)
            is WidgetData.DaySummary -> DaySummaryBody(d, zone, onDay)
            is WidgetData.Table -> TableBody(d, widget.options, zone)
            is WidgetData.Pivot -> PivotBody(d)
        }
    }
}

@Composable
private fun language(): String = LocalConfiguration.current.locales[0].toLanguageTag()

@Composable
private fun StatusBody(d: WidgetData.Status, options: WidgetOptions) {
    val colors = chartColors()
    val language = language()
    val label = d.descriptor?.values?.firstOrNull { it.id == d.value }?.label?.resolve(language) ?: d.value ?: "–"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(14.dp).clip(CircleShape).background(colors.forSlot(stateSlot(d.descriptor, d.value))))
        Spacer(Modifier.width(10.dp))
        BigValue(label, "status_value", MaterialTheme.typography.headlineSmall)
    }
    if (d.sensing == false) {
        Text(stringResource(R.string.widget_sensing_off), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val details = listOfNotNull(
        d.detail?.resolve(language),
        d.since?.let { stringResource(R.string.widget_for_duration, ValueFormat.duration(maxOf(0, d.now - it), LocalConfiguration.current.locales[0])) },
    )
    if (details.isNotEmpty()) {
        Text(details.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val confidence = d.confidence
    if (options.showConfidence && confidence != null && d.value != null) {
        val percent = (confidence * 100).roundToInt()
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("status_confidence")) {
            Text(
                stringResource(R.string.widget_confidence, percent), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(min = 112.dp),
            )
            Meter(confidence, MaterialTheme.colorScheme.primary, Modifier.weight(1f), height = 6.dp)
        }
    }
}

@Composable
private fun KpiBody(d: WidgetData.Kpi, options: WidgetOptions, zone: ZoneId) {
    val locale = LocalConfiguration.current.locales[0]
    BigValue(ValueFormat.formatIn(d.value, d.unit, options.unit, zone, locale), "kpi_value")
    val compare = options.compareTo ?: return
    val current = d.value
    val previous = d.previous
    if (current == null || previous == null) return
    val delta = current - previous
    val good = when {
        delta == 0.0 || options.better == null -> null
        options.better == Better.HIGHER -> delta > 0
        else -> delta < 0
    }
    val color = when (good) {
        true -> chartColors().goodText
        false -> MaterialTheme.colorScheme.error
        null -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val period = stringResource(if (compare == CompareTo.YESTERDAY) R.string.widget_period_yesterday else R.string.widget_period_last_week)
    val versus = stringResource(if (compare == CompareTo.YESTERDAY) R.string.widget_vs_yesterday else R.string.widget_vs_last_week)
    val magnitude = ValueFormat.formatIn(abs(delta), d.unit, options.unit, zone, locale)
    val spoken = when {
        delta > 0 -> stringResource(R.string.widget_delta_more, magnitude, period)
        delta < 0 -> stringResource(R.string.widget_delta_less, magnitude, period)
        else -> stringResource(R.string.widget_delta_same, period)
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("kpi_delta").clearAndSetSemantics { contentDescription = spoken }) {
        if (delta != 0.0) {
            Icon(if (delta > 0) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        }
        Text("${ValueFormat.signed(delta, d.unit, options.unit, zone, locale)} $versus", style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
private fun ProgressBody(d: WidgetData.Progress, options: WidgetOptions, zone: ZoneId) {
    val locale = LocalConfiguration.current.locales[0]
    val goal = d.goal?.takeIf { it > 0 }
    val value = d.value ?: 0.0
    BigValue(ValueFormat.formatIn(value, d.unit, options.unit, zone, locale), "progress_value")
    if (goal == null) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.widget_of_goal, ValueFormat.formatIn(goal, d.unit, options.unit, zone, locale)),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
        )
        Text(ValueFormat.withUnit("${(value / goal * 100).roundToInt()}", "%", locale), style = MaterialTheme.typography.labelLarge)
    }
    val colors = chartColors()
    val over = options.better == Better.LOWER && value > goal
    val reached = options.better != Better.LOWER && value >= goal
    Meter((value / goal).toFloat(), if (over) colors.warning else MaterialTheme.colorScheme.primary)
    when {
        over -> IconLabel(Icons.Filled.Warning, stringResource(R.string.widget_over_limit), colors.warning)
        reached -> IconLabel(Icons.Filled.CheckCircle, stringResource(R.string.widget_goal_reached), colors.goodText)
    }
}

@Composable
private fun CountdownBody(d: WidgetData.Countdown, zone: ZoneId) {
    val target = d.target
    when {
        target == null -> Text(stringResource(R.string.widget_countdown_none), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        target <= d.now -> Text(stringResource(R.string.widget_countdown_due), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        else -> {
            BigValue(stringResource(R.string.widget_countdown_in, ValueFormat.duration(target - d.now, LocalConfiguration.current.locales[0])), "countdown_value")
            Text(stringResource(R.string.widget_countdown_at, ValueFormat.clockTime(target, zone)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The large number of a card on one line: "in 1 h 03 min" must not leave "min" on a line of its own in a half-width
 * card, so the text shrinks (down to 14 sp) instead of wrapping.
 */
@Composable
private fun BigValue(text: String, tag: String, style: TextStyle = MaterialTheme.typography.headlineMedium) {
    Text(
        text, style = style, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = style.fontSize, stepSize = 1.sp),
        modifier = Modifier.testTag(tag),
    )
}

/** Status cues always pair colour with an icon and a label. */
@Composable
private fun IconLabel(icon: ImageVector, label: String, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}
