package com.yusuaois.stillalive.ui.scripts

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginhost.PluginState
import com.yusuaois.stillalive.core.pluginhost.PluginStatus
import com.yusuaois.stillalive.core.runtime.ScriptService
import com.yusuaois.stillalive.core.scripting.ScriptCapability
import com.yusuaois.stillalive.core.scripting.ScriptCheck
import com.yusuaois.stillalive.core.scripting.ScriptLimits
import com.yusuaois.stillalive.core.scripting.ScriptLogEntry
import com.yusuaois.stillalive.core.scripting.ScriptLogLevel
import com.yusuaois.stillalive.core.scripting.ScriptManifest
import com.yusuaois.stillalive.core.scripting.ScriptProblem
import com.yusuaois.stillalive.di.ApplicationScope
import com.yusuaois.stillalive.navigation.ScriptEditorRoute
import com.yusuaois.stillalive.ui.plugins.pluginStateLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import java.util.Locale

/** One-off messages of the editor (shown as snackbars). */
enum class EditorMessage { SAVED, RAN, EXPORTED, EXPORT_FAILED, DUPLICATE_ID, ID_CHANGED }

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ScriptEditorViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val service: ScriptService,
    @ApplicationContext private val context: Context,
    drafts: ScriptDrafts,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    private val route = savedState.toRoute<ScriptEditorRoute>()

    private val savedIdState = MutableStateFlow(route.scriptId)
    val savedId: StateFlow<String?> = savedIdState.asStateFlow()

    private val sourceState = MutableStateFlow(initialSource(route, drafts))
    val source: StateFlow<String> = sourceState.asStateFlow()

    private val problemsState = MutableStateFlow<List<ScriptProblem>>(emptyList())
    val problems: StateFlow<List<ScriptProblem>> = problemsState.asStateFlow()

    private val confirmationState = MutableStateFlow<ScriptManifest?>(null)
    val confirmation: StateFlow<ScriptManifest?> = confirmationState.asStateFlow()

    private val messageFlow = MutableSharedFlow<Pair<EditorMessage, String?>>(extraBufferCapacity = 4)
    val messages: SharedFlow<Pair<EditorMessage, String?>> = messageFlow

    val status: StateFlow<PluginStatus?> = savedIdState.flatMapLatest { id -> id?.let(service::status) ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val log: StateFlow<List<ScriptLogEntry>> = savedIdState.flatMapLatest { id -> id?.let(service::logs) ?: flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val checking = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = checking.asStateFlow()

    fun edit(text: String) {
        sourceState.value = text
    }

    /** Checks syntax and manifest; asks for the capabilities when they are new or changed, otherwise saves at once. */
    fun save() {
        viewModelScope.launch {
            checking.value = true
            val check = try { service.check(sourceState.value) } finally { checking.value = false }
            when (check) {
                is ScriptCheck.Invalid -> problemsState.value = check.problems
                is ScriptCheck.Valid -> {
                    problemsState.value = emptyList()
                    val manifest = check.manifest
                    val current = savedIdState.value
                    val existing = service.scripts.value.firstOrNull { it.id == manifest.id }
                    when {
                        current != null && manifest.id != current -> messageFlow.tryEmit(EditorMessage.ID_CHANGED to current)
                        current == null && existing != null -> messageFlow.tryEmit(EditorMessage.DUPLICATE_ID to manifest.id)
                        existing != null && existing.granted == manifest.capabilities.map { it.text }.toSet() -> store(manifest)
                        else -> confirmationState.value = manifest
                    }
                }
            }
        }
    }

    fun confirm() {
        val manifest = confirmationState.value ?: return
        confirmationState.value = null
        store(manifest)
    }

    fun dismissConfirmation() {
        confirmationState.value = null
    }

    private fun store(manifest: ScriptManifest) {
        val source = sourceState.value
        appScope.launch {
            service.save(manifest, source, manifest.capabilities)
            savedIdState.value = manifest.id
            messageFlow.tryEmit(EditorMessage.SAVED to null)
        }
    }

    fun runNow() {
        val id = savedIdState.value ?: return
        appScope.launch {
            when (val result = service.runNow(id)) {
                ActionResult.Done -> messageFlow.tryEmit(EditorMessage.RAN to null)
                is ActionResult.Failed -> messageFlow.tryEmit(EditorMessage.RAN to result.message)
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        val id = savedIdState.value ?: return
        appScope.launch { service.setEnabled(id, enabled) }
    }

    fun restart() {
        val id = savedIdState.value ?: return
        appScope.launch { service.restart(id) }
    }

    fun delete(onDeleted: () -> Unit) {
        val id = savedIdState.value ?: return onDeleted()
        appScope.launch { service.delete(id) }
        onDeleted()
    }

    fun export(uri: Uri) {
        val text = sourceState.value
        appScope.launch {
            val ok = runCatching { context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.encodeToByteArray()) } != null }.getOrDefault(false)
            messageFlow.tryEmit((if (ok) EditorMessage.EXPORTED else EditorMessage.EXPORT_FAILED) to null)
        }
    }

    fun clearLog() {
        val id = savedIdState.value ?: return
        appScope.launch { service.clearLog(id) }
    }

    private fun initialSource(route: ScriptEditorRoute, drafts: ScriptDrafts): String = when {
        route.scriptId != null -> service.scripts.value.firstOrNull { it.id == route.scriptId }?.source.orEmpty()
        route.draft -> drafts.take().orEmpty()
        route.template == null || route.template == BLANK -> BLANK_SCRIPT
        else -> runCatching { context.assets.open("${ScriptsViewModel.EXAMPLES}/${route.template}.js").use { it.readBytes().decodeToString() } }.getOrDefault(BLANK_SCRIPT)
    }

    companion object {
        val BLANK_SCRIPT = """
            // A new script — see docs/scripting.md for the whole API.
            export const manifest = {
              id: "my_script",
              name: { en: "My script", de: "Mein Skript", zh: "我的脚本" },
              version: "1.0.0",
              capabilities: ["data.read:sedentary.*", "metrics.write", "widgets"],
              triggers: [{ every: "15m" }],
              metrics: [{ id: "sitting_min", name: "Sitting today (min)", unit: "1" }],
            };

            export async function onTrigger(trigger) {
              const sitting = await sa.data.query({ metric: "sedentary.sitting_time", range: "today", agg: "sum" });
              await sa.metrics.push("sitting_min", Math.round((sitting.value ?? 0) / 60000));
              await sa.ui.widget({
                id: "sitting",
                preset: "kpi",
                title: "Sitting today (min)",
                bindings: { value: { metric: "user.my_script.sitting_min", range: "today", agg: "last" } },
              });
            }
        """.trimIndent() + "\n"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScriptEditorScreen(onDone: () -> Unit, viewModel: ScriptEditorViewModel = hiltViewModel()) {
    val source by viewModel.source.collectAsStateWithLifecycle()
    val problems by viewModel.problems.collectAsStateWithLifecycle()
    val confirmation by viewModel.confirmation.collectAsStateWithLifecycle()
    val savedId by viewModel.savedId.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val log by viewModel.log.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var confirmDelete by remember { mutableStateOf(false) }
    val texts = EditorTexts.current()
    LaunchedEffect(viewModel) { viewModel.messages.collect { (message, detail) -> snackbar.showSnackbar(texts.message(message, detail)) } }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/javascript")) { uri -> uri?.let(viewModel::export) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (savedId != null) StatusRow(status, viewModel)
            CodeEditor(source, viewModel::edit, Modifier.fillMaxWidth().height(380.dp))
            problems.forEach { p ->
                Text(
                    (p.line?.let { stringResource(R.string.script_problem_line, it) + " " } ?: "") + p.message,
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("scriptProblem"),
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = viewModel::save, enabled = !busy, modifier = Modifier.testTag("saveScript")) { Text(stringResource(R.string.script_save)) }
                OutlinedButton(onClick = viewModel::runNow, enabled = savedId != null && status?.state == PluginState.RUNNING, modifier = Modifier.testTag("runScript")) {
                    Text(stringResource(R.string.script_run_now))
                }
                OutlinedButton(onClick = { exporter.launch("${savedId ?: "script"}.js") }) { Text(stringResource(R.string.script_export)) }
                if (savedId != null) {
                    TextButton(onClick = { confirmDelete = true }, modifier = Modifier.testTag("deleteScript")) { Text(stringResource(R.string.script_delete), color = MaterialTheme.colorScheme.error) }
                }
            }
            if (savedId != null) LogView(log, viewModel::clearLog)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    confirmation?.let { manifest -> CapabilityDialog(manifest, onConfirm = viewModel::confirm, onDismiss = viewModel::dismissConfirmation) }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            text = { Text(stringResource(R.string.script_delete_question, savedId.orEmpty())) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; viewModel.delete(onDone) }) { Text(stringResource(R.string.script_delete)) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.debug_cancel)) } },
        )
    }
}

@Composable
private fun StatusRow(status: PluginStatus?, viewModel: ScriptEditorViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                status?.let { stringResource(pluginStateLabel(it.state)) } ?: "–",
                style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).testTag("scriptState"),
            )
            if (status?.state == PluginState.FAILED) {
                TextButton(onClick = viewModel::restart) { Text(stringResource(R.string.plugins_restart)) }
            }
            Switch(checked = status?.state != PluginState.DISABLED, onCheckedChange = viewModel::setEnabled, modifier = Modifier.testTag("scriptEnabled"))
        }
        status?.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}

/** Monospace editor with line numbers; no wrapping, so the numbers stay aligned with the lines. */
@Composable
private fun CodeEditor(value: String, onValueChange: (String) -> Unit, modifier: Modifier) {
    val style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurface)
    val lines = value.count { it == '\n' } + 1
    Row(
        modifier
            .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(8.dp))
            .verticalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
    ) {
        Text(
            (1..lines).joinToString("\n"), style = style.copy(color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End),
            modifier = Modifier.widthIn(min = 36.dp).padding(start = 4.dp, end = 8.dp),
        )
        BasicTextField(
            value = value, onValueChange = onValueChange, textStyle = style,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(end = 8.dp).testTag("scriptSource"),
        )
    }
}

@Composable
private fun LogView(log: List<ScriptLogEntry>, onClear: () -> Unit) {
    val time = remember { DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneId.systemDefault()) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("scriptLog")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.script_log), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (log.isNotEmpty()) TextButton(onClick = onClear) { Text(stringResource(R.string.script_log_clear)) }
        }
        if (log.isEmpty()) Text(stringResource(R.string.script_log_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        log.take(100).forEach { entry ->
            val color = when (entry.level) {
                ScriptLogLevel.ERROR -> MaterialTheme.colorScheme.error
                ScriptLogLevel.WARN -> MaterialTheme.colorScheme.tertiary
                ScriptLogLevel.INFO -> MaterialTheme.colorScheme.onSurface
            }
            val demo = if (entry.demo) " · " + stringResource(R.string.demo_data) else ""
            Text(
                "${time.format(Instant.ofEpochMilli(entry.at))}$demo  ${entry.message}",
                style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = color,
            )
        }
    }
}

@Composable
private fun CapabilityDialog(manifest: ScriptManifest, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.script_confirm_title, manifest.id)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (manifest.capabilities.isEmpty()) Text(stringResource(R.string.cap_none))
                manifest.capabilities.forEach { capability -> Text("• " + capabilityText(capability), style = MaterialTheme.typography.bodyMedium) }
                Text(stringResource(R.string.script_confirm_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag("confirmCapabilities")) { Text(stringResource(R.string.script_confirm_allow)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.debug_cancel)) } },
    )
}

@Composable
private fun capabilityText(capability: ScriptCapability): String = when (capability) {
    is ScriptCapability.DataRead -> stringResource(R.string.cap_data_read, capability.pattern)
    ScriptCapability.MetricsWrite -> stringResource(R.string.cap_metrics_write)
    ScriptCapability.EventsEmit -> stringResource(R.string.cap_events_emit)
    ScriptCapability.Notify -> stringResource(R.string.cap_notify)
    ScriptCapability.Widgets -> stringResource(R.string.cap_widgets)
    ScriptCapability.Storage -> stringResource(R.string.cap_storage, ScriptLimits.STORAGE_BYTES / 1024)
}

/** Localized snackbar texts, resolved once per composition. */
private class EditorTexts(private val texts: Map<EditorMessage, String>, private val failed: String) {
    fun message(message: EditorMessage, detail: String?): String = when {
        message == EditorMessage.RAN && detail != null -> "$failed: $detail"
        detail != null -> texts.getValue(message).format(detail)
        else -> texts.getValue(message)
    }

    companion object {
        @Composable
        fun current() = EditorTexts(
            mapOf(
                EditorMessage.SAVED to stringResource(R.string.script_saved),
                EditorMessage.RAN to stringResource(R.string.script_ran),
                EditorMessage.EXPORTED to stringResource(R.string.script_exported),
                EditorMessage.EXPORT_FAILED to stringResource(R.string.script_export_failed),
                EditorMessage.DUPLICATE_ID to stringResource(R.string.script_duplicate_id),
                EditorMessage.ID_CHANGED to stringResource(R.string.script_id_changed),
            ),
            stringResource(R.string.script_run_failed),
        )
    }
}
