package com.yusuaois.stillalive.ui.settings

import com.yusuaois.stillalive.core.ui.layout.EqualWidthRows
import android.content.Context
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.platform.service.SensingService
import dagger.hilt.android.qualifiers.ApplicationContext
import com.yusuaois.stillalive.core.model.data.DndWindow
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.PluginFactory
import com.yusuaois.stillalive.core.pluginapi.PluginKind
import com.yusuaois.stillalive.core.pluginapi.SettingField
import com.yusuaois.stillalive.core.pluginapi.SettingsSchema
import com.yusuaois.stillalive.core.runtime.CoreSettings
import com.yusuaois.stillalive.core.runtime.RuntimeEnvironment
import com.yusuaois.stillalive.core.ui.format.DateFormats
import com.yusuaois.stillalive.core.ui.format.ValueFormat
import com.yusuaois.stillalive.di.ApplicationScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import com.yusuaois.stillalive.ui.common.BackgroundRunningCard
import java.util.Locale
import javax.inject.Inject

data class SettingsSection(val owner: PluginId, val title: LocalizedText?, val schema: SettingsSchema)

/** The settings page, generated from the settings schemas of the core and of every plugin. */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val env: RuntimeEnvironment,
    plugins: Set<@JvmSuppressWildcards PluginFactory>,
    @ApplicationScope private val appScope: CoroutineScope,
    private val appState: AppState,
    private val logger: Logger,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    val sensingEnabled: StateFlow<Boolean> = appState.sensingEnabled

    fun setSensing(enabled: Boolean) {
        appState.setSensingEnabled(enabled)
        if (enabled) SensingService.start(context, logger)
    }

    val sections: List<SettingsSection> = listOf(SettingsSection(PluginId.CORE, null, CoreSettings.schema)) +
        plugins.sortedBy { it.manifest.id.value }
            .filter { it.manifest.settings.fields.isNotEmpty() && it.manifest.kind != PluginKind.EXPORTER && it.manifest.id.value !in OWN_PAGES }
            .map { SettingsSection(it.manifest.id, it.manifest.displayName, it.manifest.settings) }

    val exporters: List<LocalizedText> = plugins.filter { it.manifest.kind == PluginKind.EXPORTER }.map { it.manifest.displayName }

    val safety: LocalizedText? = plugins.firstOrNull { it.manifest.id.value == SAFETY }?.manifest?.displayName

    private companion object {
        const val SAFETY = "safety"
        val OWN_PAGES = setOf(SAFETY)
    }

    val values: StateFlow<Map<PluginId, Map<String, JsonPrimitive>>> =
        combine(
            sections.map { s ->
                env.settingsStore.observe(s.owner).map { s.owner to if (s.owner == PluginId.CORE) CoreSettings.migrateLegacy(it) else it }
            },
        ) { it.toMap() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun set(owner: PluginId, field: SettingField, value: JsonPrimitive) {
        val valid = field.validate(value) ?: return
        appScope.launch { env.settingsStore.set(owner, field.key, if (valid == field.defaultValue) null else valid) }
    }

    fun reset(owner: PluginId, field: SettingField) {
        appScope.launch { env.settingsStore.set(owner, field.key, null) }
    }

    /** Back to the default thigh angle (60°). */
    fun resetCalibration() {
        appScope.launch { env.settingsStore.set(PluginId.CORE, CoreSettings.ACTIVITY_CALIBRATION, null) }
    }
}

@Composable
fun SettingsScreen(
    onShowOnboarding: () -> Unit,
    onOpenExport: () -> Unit = {},
    onOpenSafety: () -> Unit = {},
    onOpenCalibration: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val values by viewModel.values.collectAsStateWithLifecycle()
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    val sensing by viewModel.sensingEnabled.collectAsStateWithLifecycle()
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth().testTag("settings_sensing")) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.settings_sensing_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Switch(checked = sensing, onCheckedChange = viewModel::setSensing, modifier = Modifier.testTag("settings_sensing_switch"))
                }
                Text(
                    stringResource(if (sensing) R.string.settings_sensing_on else R.string.settings_sensing_off),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (sensing) BackgroundRunningCard()
        viewModel.sections.forEach { section ->
            Text(
                section.title?.resolve(language) ?: stringResource(R.string.settings_section_core),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (section.owner == PluginId.CORE && section.title == null) LanguageSetting()
            section.schema.fields.forEach { field ->
                val stored = values[section.owner]?.get(field.key)
                SettingRow(
                    owner = section.owner, field = field, value = stored ?: field.defaultValue, isDefault = stored == null, language = language,
                    onSet = { viewModel.set(section.owner, field, it) }, onReset = { viewModel.reset(section.owner, field) },
                )
            }
            HorizontalDivider()
            if (section.owner == PluginId.CORE && section.title == null) {
                RecognitionSection(values[PluginId.CORE].orEmpty(), language, onOpenCalibration, viewModel)
                HorizontalDivider()
            }
        }
        viewModel.safety?.let { name ->
            Text(name.resolve(language), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
            Text(stringResource(R.string.settings_safety_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onOpenSafety, modifier = Modifier.testTag("settings_open_safety")) { Text(stringResource(R.string.settings_open_safety)) }
            HorizontalDivider()
        }
        viewModel.exporters.forEach { name ->
            Text(name.resolve(language), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
            Text(stringResource(R.string.settings_export_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onOpenExport, modifier = Modifier.testTag("settings_open_export")) { Text(stringResource(R.string.settings_open_export)) }
            HorizontalDivider()
        }
        OutlinedButton(onClick = onShowOnboarding) { Text(stringResource(R.string.settings_show_onboarding)) }
    }
}

@Composable
internal fun SettingRow(
    owner: PluginId, field: SettingField, value: JsonPrimitive, isDefault: Boolean, language: String,
    onSet: (JsonPrimitive) -> Unit, onReset: () -> Unit,
) {
    val tag = "setting_${owner.value}_${field.key}"
    Column(modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(field.label.resolve(language), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            if (!isDefault) {
                IconButton(onClick = onReset, modifier = Modifier.testTag("${tag}_reset")) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.settings_reset))
                }
            }
        }
        FieldEditor(field, value, tag, onSet)
        field.help?.let { Text(it.resolve(language), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (field.healthRelated) {
            Text(stringResource(R.string.not_medical_advice), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FieldEditor(field: SettingField, value: JsonPrimitive, tag: String, onSet: (JsonPrimitive) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val language = locale.toLanguageTag()
    when (field) {
        is SettingField.IntField -> {
            val v = value.intOrNull ?: field.default
            Stepper(field.unit?.let { ValueFormat.withUnit("$v", it, locale) } ?: "$v", tag, v > field.min, v < field.max,
                onMinus = { onSet(JsonPrimitive((v - field.step).coerceAtLeast(field.min))) },
                onPlus = { onSet(JsonPrimitive((v + field.step).coerceAtMost(field.max))) })
        }
        is SettingField.DecimalField -> {
            val v = value.doubleOrNull ?: field.default
            Stepper(String.format(locale, "%.1f", v), tag, v > field.min + 1e-9, v < field.max - 1e-9,
                onMinus = { onSet(JsonPrimitive(roundStep(v - field.step, field.step).coerceAtLeast(field.min))) },
                onPlus = { onSet(JsonPrimitive(roundStep(v + field.step, field.step).coerceAtMost(field.max))) })
        }
        is SettingField.DurationField -> {
            val v = value.longOrNull ?: field.defaultMs
            val step = when (field.displayUnit) { "s" -> 10_000L; "h" -> 3_600_000L; else -> 5 * 60_000L }
            Stepper(ValueFormat.duration(v, locale), tag, v > field.minMs, v < field.maxMs,
                onMinus = { onSet(JsonPrimitive((v - step).coerceAtLeast(field.minMs))) },
                onPlus = { onSet(JsonPrimitive((v + step).coerceAtMost(field.maxMs))) })
        }
        is SettingField.TimeOfDayField -> TimeField(value.content, tag) { onSet(JsonPrimitive(it)) }
        is SettingField.BoolField -> Switch(checked = value.booleanOrNull ?: field.default, onCheckedChange = { onSet(JsonPrimitive(it)) }, modifier = Modifier.testTag("${tag}_switch"))
        is SettingField.TimeWindowsField -> DndWindowsEditor(DndWindow.decode(value.content) ?: field.default, tag) { onSet(JsonPrimitive(DndWindow.encode(it))) }
        is SettingField.TextField -> TextSettingEditor(field, value.content, tag, onSet)
        is SettingField.EnumField -> EqualWidthRows {
            field.options.forEach { option ->
                FilterChip(
                    selected = value.content == option.id, onClick = { onSet(JsonPrimitive(option.id)) },
                    label = { Text(option.label.resolve(language), textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.fillMaxWidth()) },
                )
            }
        }
    }
}

private fun roundStep(v: Double, step: Double) = Math.round(v / step) * step

/** Edits a text setting; the value is saved with "Save" (or the keyboard's Done) once it is valid. */
@Composable
private fun TextSettingEditor(field: SettingField.TextField, value: String, tag: String, onSet: (JsonPrimitive) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    var shown by remember { mutableStateOf(!field.secret) }
    val valid = field.validate(JsonPrimitive(text)) != null
    val save = { if (valid && text != value) onSet(JsonPrimitive(text)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.take(field.maxLength) },
            singleLine = true,
            isError = !valid,
            visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
            trailingIcon = if (field.secret) {
                { TextButton(onClick = { shown = !shown }) { Text(stringResource(if (shown) R.string.setting_text_hide else R.string.setting_text_show)) } }
            } else null,
            modifier = Modifier.weight(1f).testTag("${tag}_text"),
        )
        TextButton(onClick = save, enabled = valid && text != value, modifier = Modifier.testTag("${tag}_save")) { Text(stringResource(R.string.setting_text_save)) }
    }
}

@Composable
private fun Stepper(text: String, tag: String, canDecrease: Boolean, canIncrease: Boolean, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = onMinus, enabled = canDecrease, modifier = Modifier.width(STEPPER_BUTTON).testTag("${tag}_minus")) { Text("−", style = MaterialTheme.typography.titleLarge) }
        Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 120.dp).padding(horizontal = 8.dp).testTag("${tag}_value"))
        OutlinedButton(onClick = onPlus, enabled = canIncrease, modifier = Modifier.width(STEPPER_BUTTON).testTag("${tag}_plus")) { Icon(Icons.Filled.Add, contentDescription = null) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimeField(value: String, tag: String, onSet: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.testTag("${tag}_time")) { Text(value) }
    if (open) {
        val parts = value.split(":")
        val state = rememberTimePickerState(initialHour = parts[0].toInt(), initialMinute = parts[1].toInt(), is24Hour = true)
        AlertDialog(
            onDismissRequest = { open = false },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(onClick = {
                    open = false
                    onSet(String.format(Locale.ROOT, "%02d:%02d", state.hour, state.minute))
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.debug_cancel)) } },
        )
    }
}

/**
 * Activity recognition: which model runs, the calibration and the cap of presumed sitting. Live sensing uses v2 (phone
 * in the front trouser pocket), replays use v1.
 */
@Composable
private fun RecognitionSection(stored: Map<String, JsonPrimitive>, language: String, onOpenCalibration: () -> Unit, viewModel: SettingsViewModel) {
    Text(stringResource(R.string.settings_recognition), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
    Text(stringResource(R.string.settings_recognition_model), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("settings_recognition_model"))
    val calibration = CoreSettings.calibration(stored)
    if (calibration == null) {
        Text(stringResource(R.string.settings_recognition_uncalibrated), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("settings_calibration_status"))
    } else {
        Text(
            stringResource(R.string.settings_recognition_calibrated, java.time.Instant.ofEpochMilli(calibration.at).atZone(java.time.ZoneId.systemDefault()).format(DateFormats.mediumDate(LocalConfiguration.current.locales[0])), thresholdDegrees(calibration.sitThreshold)),
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("settings_calibration_status"),
        )
        CalibrationSummary(calibration)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onOpenCalibration, modifier = Modifier.testTag("settings_calibrate")) {
            Text(stringResource(if (calibration == null) R.string.settings_calibrate else R.string.settings_calibrate_again))
        }
        if (calibration != null) {
            TextButton(onClick = viewModel::resetCalibration, modifier = Modifier.testTag("settings_calibration_reset")) { Text(stringResource(R.string.settings_calibration_reset)) }
        }
    }
    CoreSettings.recognitionSchema.fields.forEach { field ->
        val value = stored[field.key]
        SettingRow(
            owner = PluginId.CORE, field = field, value = value ?: field.defaultValue, isDefault = value == null, language = language,
            onSet = { viewModel.set(PluginId.CORE, field, it) }, onReset = { viewModel.reset(PluginId.CORE, field) },
        )
    }
}

private val STEPPER_BUTTON = 64.dp
