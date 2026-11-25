package com.yusuaois.stillalive.core.ui.widget

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.yusuaois.stillalive.core.model.widget.WidgetOptions
import com.yusuaois.stillalive.core.model.widget.WidgetPresets
import com.yusuaois.stillalive.core.ui.R
import com.yusuaois.stillalive.core.ui.format.DateFormats
import com.yusuaois.stillalive.core.ui.format.ValueFormat
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * Daily review (`day_summary` preset): one local day, yesterday by default, with arrows and a date picker; [onDay]
 * receives the new day as an offset from today.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DaySummaryBody(d: WidgetData.DaySummary, zone: ZoneId, onDay: (Int) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val language = locale.toLanguageTag()
    val today = d.date.minusDays(d.shift.toLong())
    var picking by remember { mutableStateOf(false) }
    val dayName = when (d.shift) {
        0 -> stringResource(R.string.widget_today)
        -1 -> stringResource(R.string.widget_yesterday)
        else -> null
    }
    val dateText = d.date.format(DateFormats.dayHeader(locale))
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        IconButton(onClick = { onDay(d.shift - 1) }, enabled = d.shift > -WidgetPresets.MAX_DAYS_BACK, modifier = Modifier.testTag("day_previous")) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(R.string.widget_previous_day))
        }
        TextButton(onClick = { picking = true }, modifier = Modifier.weight(1f).testTag("day_pick")) {
            Text(
                listOfNotNull(dayName, dateText).joinToString(" · "), style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            )
        }
        IconButton(onClick = { onDay(d.shift + 1) }, enabled = d.shift < 0, modifier = Modifier.testTag("day_next")) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.widget_next_day))
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("day_summary_items")) {
        d.items.forEach { item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.label.resolve(language), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(ValueFormat.formatIn(item.value, item.unit, item.display, zone, locale), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    if (picking) {
        val earliest = today.minusDays(WidgetPresets.MAX_DAYS_BACK.toLong())
        val state = rememberDatePickerState(
            initialSelectedDateMillis = d.date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    val date = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate()
                    return !date.isAfter(today) && !date.isBefore(earliest)
                }
                override fun isSelectableYear(year: Int) = year in earliest.year..today.year
            },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    picking = false
                    state.selectedDateMillis?.let { ms ->
                        val picked = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                        onDay(ChronoUnit.DAYS.between(today, picked).toInt())
                    }
                }) { Text(stringResource(R.string.widget_ok)) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(R.string.widget_cancel)) } },
        ) { DatePicker(state = state) }
    }
}

/** Seven-day table (`table` preset): one row per day, newest first, and the average of the complete days. */
@Composable
internal fun TableBody(d: WidgetData.Table, options: WidgetOptions, zone: ZoneId) {
    val locale = LocalConfiguration.current.locales[0]
    val language = locale.toLanguageTag()
    val dayFormat = DateFormats.shortDay(locale)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("table")) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(stringResource(R.string.widget_day), style = MaterialTheme.typography.labelMedium, color = muted, modifier = Modifier.weight(1.2f))
            d.columns.forEach { c ->
                Text(c.label.resolve(language), style = MaterialTheme.typography.labelMedium, color = muted, textAlign = TextAlign.End, maxLines = 2, modifier = Modifier.weight(1f))
            }
        }
        HorizontalDivider()
        d.days.indices.reversed().forEach { i ->
            val day = d.days[i]
            val running = day.end > d.now
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    Instant.ofEpochMilli(day.start).atZone(zone).toLocalDate().format(dayFormat) + if (running) " •" else "",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1.2f),
                )
                d.columns.forEach { c ->
                    Text(ValueFormat.formatIn(c.values[i], c.unit, c.display, zone, locale), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                }
            }
        }
        if (options.averageLine) {
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                Text("Ø", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1.2f))
                d.columns.forEach { c ->
                    val mean = SeriesMath.completeMean(d.days.mapIndexed { i, b -> b.copy(value = c.values[i]) }, d.now)
                    Text(ValueFormat.formatIn(mean, c.unit, c.display, zone, locale), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                }
            }
            Text(stringResource(R.string.widget_average_complete), style = MaterialTheme.typography.labelSmall, color = muted)
        }
    }
}
