package com.yusuaois.stillalive.core.ui.widget

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.yusuaois.stillalive.core.ui.R
import kotlin.math.roundToInt

/**
 * `pivot` preset: rows × columns of grouped events; each cell shows the share of events with value 1 and their count,
 * e.g. "62 % · 8".
 */
@Composable
internal fun PivotBody(d: WidgetData.Pivot) {
    if (d.rows.isEmpty()) {
        Text(stringResource(R.string.widget_list_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("pivot")) {
        Row(Modifier.fillMaxWidth()) {
            Text("", modifier = Modifier.weight(1.6f))
            d.columns.forEach { c ->
                Text(
                    d.columnLabels[c]?.resolve(language) ?: c, style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.End, modifier = Modifier.weight(1f),
                )
            }
        }
        d.rows.forEach { r ->
            Row(Modifier.fillMaxWidth()) {
                Text(d.rowLabels[r]?.resolve(language) ?: r, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1.6f))
                d.columns.forEach { c ->
                    val cell = d.cells[r to c]
                    Text(
                        cell?.let { (share, n) -> "${(share * 100).roundToInt()} % · $n" } ?: "–",
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End, modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
