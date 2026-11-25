package com.yusuaois.stillalive.core.ui.widget

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import com.yusuaois.stillalive.core.ui.layout.EqualWidthRows
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.FieldType
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.widget.ButtonInput
import com.yusuaois.stillalive.core.model.widget.WidgetButton
import com.yusuaois.stillalive.core.model.widget.WidgetOptions
import com.yusuaois.stillalive.core.ui.R
import com.yusuaois.stillalive.core.ui.format.ValueFormat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Event records (`list` preset). With `editAction`/`deleteAction` each row can be corrected (payload field and time of
 * day) or removed after confirmation; both are sent to the owner's actions via [onAction].
 */
@Composable
internal fun ListBody(d: WidgetData.EventList, options: WidgetOptions, zone: ZoneId, onAction: (WidgetButton) -> Unit) {
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    val locale = LocalConfiguration.current.locales[0]
    if (d.events.isEmpty()) {
        Text(stringResource(R.string.widget_list_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    var editing by remember { mutableStateOf<Event?>(null) }
    var deleting by remember { mutableStateOf<Event?>(null) }
    d.events.forEach { e ->
        val descriptor = d.descriptors[e.type]
        val details = descriptor?.fields.orEmpty()
            .filter { it.unit != null && it.type in setOf(FieldType.INT, FieldType.LONG, FieldType.DOUBLE) }
            .mapNotNull { f -> (e.payload[f.name] as? JsonPrimitive)?.doubleOrNull?.let { ValueFormat.format(it, f.unit!!, zone, locale) } }
            .joinToString(" · ")
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("list_row_${e.id}")) {
            Text(ValueFormat.clockTime(e.at, zone), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(52.dp))
            Text(descriptor?.displayName?.resolve(language) ?: e.type.value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.bodyMedium)
            if (options.editAction != null) {
                IconButton(onClick = { editing = e }, modifier = Modifier.testTag("list_edit_${e.id}")) {
                    Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.widget_edit))
                }
            }
            if (options.deleteAction != null) {
                IconButton(onClick = { deleting = e }, modifier = Modifier.testTag("list_delete_${e.id}")) {
                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.widget_delete))
                }
            }
        }
    }
    editing?.let { e ->
        val field = options.editField!!
        val unit = d.descriptors[e.type]?.fields?.firstOrNull { it.name == field }?.unit
        EditEventDialog(
            event = e, field = field, unit = unit, zone = zone,
            onDismiss = { editing = null },
            onSave = { at, value ->
                editing = null
                onAction(WidgetButton(LocalizedText.verbatim("edit"), options.editAction!!, JsonObject(mapOf("id" to JsonPrimitive(e.id), "at" to JsonPrimitive(at), "value" to JsonPrimitive(value)))))
            },
        )
    }
    deleting?.let { e ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            text = { Text(stringResource(R.string.widget_delete_confirm, ValueFormat.clockTime(e.at, zone))) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    onAction(WidgetButton(LocalizedText.verbatim("delete"), options.deleteAction!!, JsonObject(mapOf("id" to JsonPrimitive(e.id)))))
                }, modifier = Modifier.testTag("list_delete_confirm")) { Text(stringResource(R.string.widget_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.widget_cancel)) } },
        )
    }
}

/** Corrects the amount ([field]) and the time of day of a record; the date stays. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditEventDialog(event: Event, field: String, unit: String?, zone: ZoneId, onDismiss: () -> Unit, onSave: (Long, Double) -> Unit) {
    val time = Instant.ofEpochMilli(event.at).atZone(zone)
    val initial = (event.payload[field] as? JsonPrimitive)?.doubleOrNull
    var input by remember { mutableStateOf(selectedAll(initial?.let(::plain) ?: "")) }
    var pickingTime by remember { mutableStateOf(false) }
    val timeState = rememberTimePickerState(initialHour = time.hour, initialMinute = time.minute, is24Hour = true)
    val value = input.text.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.widget_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.semantics { testTagsAsResourceId = true }) {
                OutlinedTextField(
                    value = input, onValueChange = { if (it.text.length <= 8) input = it }, singleLine = true, isError = value == null,
                    label = { Text(stringResource(R.string.widget_amount)) }, suffix = unit?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.focusRequester(focus).testTag("edit_value"),
                )
                OutlinedButton(onClick = { pickingTime = !pickingTime }, modifier = Modifier.testTag("edit_time")) {
                    Text(stringResource(R.string.widget_time) + " " + String.format(Locale.ROOT, "%02d:%02d", timeState.hour, timeState.minute))
                }
                if (pickingTime) TimePicker(state = timeState)
            }
        },
        confirmButton = {
            TextButton(enabled = value != null, onClick = {
                val at = time.withHour(timeState.hour).withMinute(timeState.minute).toInstant().toEpochMilli()
                onSave(at, value!!)
            }, modifier = Modifier.testTag("edit_save")) { Text(stringResource(R.string.widget_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.widget_cancel)) } },
    )
}

/** Buttons of the `actions` preset; a button with an `input` first asks for a number (e.g. "Other amount"). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActionsBody(d: WidgetData.Actions, onAction: (WidgetButton) -> Unit) {
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    var asking by remember { mutableStateOf<WidgetButton?>(null) }
    EqualWidthRows {
        d.buttons.forEachIndexed { i, button ->
            FilledTonalButton(onClick = { if (button.input == null) onAction(button) else asking = button }, modifier = Modifier.testTag("widget_action_$i")) {
                Text(button.label.resolve(language), maxLines = 1)
            }
        }
    }
    asking?.let { button ->
        val input = button.input ?: return@let
        NumberInputDialog(button.label.resolve(language), input, onDismiss = { asking = null }) { value ->
            asking = null
            onAction(button.copy(args = JsonObject(button.args + (input.arg to JsonPrimitive(value)))))
        }
    }
}

@Composable
private fun NumberInputDialog(title: String, input: ButtonInput, onDismiss: () -> Unit, onConfirm: (Double) -> Unit) {
    var field by remember { mutableStateOf(selectedAll(input.default?.let(::plain) ?: "")) }
    val value = field.text.replace(',', '.').toDoubleOrNull()?.takeIf { it in input.min..input.max }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = field, onValueChange = { if (it.text.length <= 8) field = it }, singleLine = true, isError = field.text.isNotEmpty() && value == null,
                suffix = input.unit?.let { { Text(it) } },
                supportingText = { Text(stringResource(R.string.widget_input_range, plain(input.min), plain(input.max))) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.semantics { testTagsAsResourceId = true }.focusRequester(focus).testTag("input_value"),
            )
        },
        confirmButton = {
            TextButton(enabled = value != null, onClick = { onConfirm(value!!) }, modifier = Modifier.testTag("input_ok")) { Text(stringResource(R.string.widget_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.widget_cancel)) } },
    )
}

private fun selectedAll(text: String) = TextFieldValue(text, selection = TextRange(0, text.length))

private fun plain(v: Double): String = if (v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else v.toString()
