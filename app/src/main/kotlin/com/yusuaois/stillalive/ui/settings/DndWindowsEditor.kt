package com.yusuaois.stillalive.ui.settings

import androidx.compose.ui.text.style.TextAlign
import com.yusuaois.stillalive.core.ui.layout.EqualWidthRows
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.runtime.CoreDefaults
import com.yusuaois.stillalive.core.model.data.DndWindow
import java.time.DayOfWeek
import java.time.format.TextStyle

/**
 * Editor of a `time_windows` setting (Do-Not-Disturb): one card per window with name, start, end and weekdays; windows
 * can be added and removed. Every valid change is saved at once.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DndWindowsEditor(windows: List<DndWindow>, tag: String, onChange: (List<DndWindow>) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val newName = stringResource(R.string.dnd_new_window)
    val sleepName = stringResource(R.string.dnd_default_sleep)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        if (windows.isEmpty()) {
            Text(stringResource(R.string.dnd_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        windows.forEachIndexed { index, window ->
            fun replace(updated: DndWindow) = onChange(windows.toMutableList().also { it[index] = updated })
            Card(modifier = Modifier.fillMaxWidth().testTag("${tag}_window_$index")) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // keyed by position, not name: every keystroke is saved, so a name key would reset the field
                        var name by remember(index, windows.size) { mutableStateOf(if (window.name == CoreDefaults.SLEEP_WINDOW_NAME) sleepName else window.name) }
                        OutlinedTextField(
                            value = name,
                            onValueChange = { text ->
                                name = text.take(DndWindow.MAX_NAME)
                                if (name.isNotBlank()) replace(window.copy(name = name.trim()))
                            },
                            label = { Text(stringResource(R.string.dnd_name)) },
                            singleLine = true,
                            isError = name.isBlank(),
                            modifier = Modifier.weight(1f).testTag("${tag}_window_${index}_name"),
                        )
                        IconButton(
                            onClick = { onChange(windows.filterIndexed { i, _ -> i != index }) },
                            modifier = Modifier.testTag("${tag}_window_${index}_delete"),
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.dnd_delete))
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TimeField(window.start, "${tag}_window_${index}_start") { start -> if (start != window.end) replace(window.copy(start = start)) }
                        Text("–")
                        TimeField(window.end, "${tag}_window_${index}_end") { end -> if (end != window.start) replace(window.copy(end = end)) }
                        if (window.window.wrapsMidnight) {
                            Text(stringResource(R.string.dnd_next_day), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    EqualWidthRows(spacing = 4.dp, maxPerRow = 7) {
                        DndWindow.DAY_CODES.forEachIndexed { d, code ->
                            val selected = code in window.days
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val days = if (selected) window.days - code else DndWindow.DAY_CODES.filter { it in window.days || it == code }
                                    if (days.isNotEmpty()) replace(window.copy(days = days))
                                },
                                label = { Text(DayOfWeek.entries[d].getDisplayName(TextStyle.SHORT_STANDALONE, locale), textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.fillMaxWidth()) },
                                modifier = Modifier.testTag("${tag}_window_${index}_$code"),
                            )
                        }
                    }
                }
            }
        }
        if (windows.size < DndWindow.MAX_WINDOWS) {
            OutlinedButton(
                onClick = { onChange(windows + DndWindow(newName, "10:00", "11:30", listOf("MON", "TUE", "WED", "THU", "FRI"))) },
                modifier = Modifier.testTag("${tag}_add"),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Text(stringResource(R.string.dnd_add), modifier = Modifier.padding(start = 4.dp))
            }
        }
    }
}
