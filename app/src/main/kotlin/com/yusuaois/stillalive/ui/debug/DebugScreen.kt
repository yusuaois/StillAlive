package com.yusuaois.stillalive.ui.debug

import com.yusuaois.stillalive.core.ui.layout.EqualWidthRows
import com.yusuaois.stillalive.core.ui.layout.ChipLabel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.sensing.recording.PhoneLocation
import com.yusuaois.stillalive.core.sensing.replay.ReplaySpeed
import com.yusuaois.stillalive.ui.common.BackgroundRunningCard
import java.util.Locale
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** Debug page: data source and replay, recognition, actions, recording, device diagnostics, event log, JS probe. */
@Composable
fun DebugScreen(
    onOpenRecording: () -> Unit,
    viewModel: DebugViewModel = hiltViewModel(),
    recording: RecordingViewModel = hiltViewModel(),
    diagnostics: DiagnosticsViewModel = hiltViewModel(),
) {
    val runtime by viewModel.runtime.collectAsStateWithLifecycle()
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SourceCard(viewModel, runtime)
        RecognitionCard(runtime)
        ActionsCard(viewModel)
        RecordingCard(recording, onOpenRecording)
        BackgroundRunningCard()
        DeviceCheckCard(diagnostics) { title, content -> Section(title, content) }
        LongRunCard(diagnostics) { title, content -> Section(title, content) }
        EventLogCard(viewModel)
        JsProbeCard(viewModel)
    }
}

@Composable
private fun Section(title: Int, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceCard(viewModel: DebugViewModel, info: RuntimeInfo?) {
    val sensing by viewModel.sensingEnabled.collectAsStateWithLifecycle()
    val scenarios by viewModel.scenarios.collectAsStateWithLifecycle()
    val selected by viewModel.selectedScenario.collectAsStateWithLifecycle()
    val speed by viewModel.selectedSpeed.collectAsStateWithLifecycle()
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    Section(R.string.debug_source) {
        if (info == null) {
            Text(stringResource(R.string.debug_no_session))
        } else {
            Text(stringResource(R.string.debug_session_line, info.realm.name, info.state.name, info.sessionId), modifier = Modifier.testTag("runtimeSession"))
            if (info.realm == Realm.REPLAY) Text(stringResource(R.string.demo_data), color = MaterialTheme.colorScheme.tertiary)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = sensing, onCheckedChange = viewModel::setLiveSensing, modifier = Modifier.testTag("liveSensing"))
            Text(stringResource(R.string.debug_live_sensing))
        }
        HorizontalDivider()
        Text(stringResource(R.string.debug_scenario), style = MaterialTheme.typography.labelLarge)
        EqualWidthRows {
            scenarios.forEach { s ->
                FilterChip(
                    selected = s.id == selected, onClick = { viewModel.selectScenario(s.id) },
                    label = { ChipLabel("${s.name.resolve(language)} (${s.minutes.toInt()} min)") },
                    modifier = Modifier.testTag("scenario_${s.id}"),
                )
            }
        }
        Text(stringResource(R.string.debug_speed), style = MaterialTheme.typography.labelLarge)
        EqualWidthRows {
            listOf(ReplaySpeed.X1, ReplaySpeed.X10, ReplaySpeed.X60, ReplaySpeed.X120).forEach { s ->
                FilterChip(selected = s == speed, onClick = { viewModel.selectSpeed(s) }, label = { ChipLabel("${s.factor.toInt()}×") }, modifier = Modifier.testTag("speed_${s.name}"))
            }
        }
        EqualWidthRows {
            Button(onClick = viewModel::startReplay, modifier = Modifier.testTag("startReplay")) { Text(stringResource(R.string.debug_start_replay)) }
            OutlinedButton(onClick = viewModel::backToLive, enabled = info?.realm == Realm.REPLAY, modifier = Modifier.testTag("backToLive")) {
                Text(stringResource(R.string.debug_back_to_live))
            }
        }
        info?.replay?.let { replay ->
            HorizontalDivider()
            Text(
                stringResource(R.string.debug_replay_line, replay.scenario, replay.speed.factor.toInt(), replay.virtualTime, replay.progressPercent) +
                    if (replay.finished) " · " + stringResource(R.string.debug_replay_finished) else "",
                modifier = Modifier.testTag("runtimeReplay"),
            )
            LinearProgressIndicator(progress = { replay.progressPercent / 100f }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.debug_truth, replay.truth.name), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("runtimeTruth"))
            EqualWidthRows {
                OutlinedButton(onClick = viewModel::togglePause, enabled = !replay.finished, modifier = Modifier.testTag("pauseResume")) {
                    Text(stringResource(if (replay.playing) R.string.debug_pause else R.string.debug_resume))
                }
                OutlinedButton(onClick = { viewModel.seek(10.minutes) }, enabled = !replay.finished, modifier = Modifier.testTag("seek10m")) { Text(stringResource(R.string.debug_seek_10m)) }
                OutlinedButton(onClick = { viewModel.seek(1.hours) }, enabled = !replay.finished, modifier = Modifier.testTag("seek1h")) { Text(stringResource(R.string.debug_seek_1h)) }
            }
        }
    }
}

@Composable
private fun RecognitionCard(info: RuntimeInfo?) {
    var showFeatures by remember { mutableStateOf(false) }
    Section(R.string.debug_recognition) {
        if (info == null) return@Section
        Text(
            stringResource(R.string.debug_posture_line, info.posture.name, String.format(Locale.ROOT, "%.2f", info.confidence)),
            style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("runtimePosture"),
        )
        Text(stringResource(R.string.debug_class_line, info.activityClass.name, info.since), style = MaterialTheme.typography.bodySmall)
        val window = info.window
        if (window == null) {
            Text(stringResource(R.string.debug_no_window), style = MaterialTheme.typography.bodySmall)
            return@Section
        }
        Text(stringResource(R.string.debug_window_line, window.end, window.variant.name), style = MaterialTheme.typography.bodySmall)
        window.probabilities.forEach { (cls, p) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(cls.name, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(150.dp))
                LinearProgressIndicator(progress = { p.toFloat() }, modifier = Modifier.weight(1f).testTag("prob_${cls.name}"))
                Text(String.format(Locale.ROOT, "%3.0f %%", p * 100), style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(48.dp))
            }
        }
        TextButton(onClick = { showFeatures = !showFeatures }) { Text(stringResource(R.string.debug_features, window.features.size)) }
        if (showFeatures) {
            window.features.chunked(2).forEach { pair ->
                Row {
                    pair.forEach { (name, value) ->
                        Text(
                            "$name ${String.format(Locale.ROOT, "%.3f", value)}",
                            style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionsCard(viewModel: DebugViewModel) {
    var confirmClear by remember { mutableStateOf(false) }
    Section(R.string.debug_actions) {
        EqualWidthRows(maxPerRow = 2) {
            Button(onClick = viewModel::sendTestNotification, modifier = Modifier.testTag("testNotification")) { Text(stringResource(R.string.debug_test_notification)) }
            OutlinedButton(onClick = { confirmClear = true }, modifier = Modifier.testTag("clearToday")) { Text(stringResource(R.string.debug_clear_today)) }
        }
        if (viewModel.debugBuild) {
            val result by viewModel.safetyTest.collectAsStateWithLifecycle()
            Text(stringResource(R.string.debug_safety_test_hint), style = MaterialTheme.typography.bodySmall)
            EqualWidthRows(maxPerRow = 3) {
                listOf(1, 2, 10).forEach { minutes ->
                    OutlinedButton(onClick = { viewModel.testSafetyCheck(minutes) }, modifier = Modifier.testTag("safetyTest_$minutes")) {
                        Text(stringResource(R.string.debug_safety_test, minutes))
                    }
                }
            }
            result?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("safetyTestResult")) }
        }
    }
    if (viewModel.debugBuild) DiaryCard(viewModel)
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            text = { Text(stringResource(R.string.debug_clear_confirm)) },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; viewModel.clearToday() }, modifier = Modifier.testTag("clearConfirm")) { Text(stringResource(R.string.debug_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.debug_cancel)) } },
        )
    }
}

/** Recording status and the button to the recording page. */
@Composable
private fun RecordingCard(viewModel: RecordingViewModel, onOpen: () -> Unit) {
    val active by viewModel.active.collectAsStateWithLifecycle()
    val files by viewModel.files.collectAsStateWithLifecycle()
    Section(R.string.recording_title) {
        Text(stringResource(R.string.recording_hint), style = MaterialTheme.typography.bodySmall)
        active?.let { Text(pluralStringResource(R.plurals.recording_active, it.rows.toInt(), it.file.name, it.rows.toInt()), modifier = Modifier.testTag("recordingStatus")) }
        Text(pluralStringResource(R.plurals.recording_file_count, files.size, files.size), style = MaterialTheme.typography.bodySmall)
        Button(onClick = onOpen, modifier = Modifier.testTag("openRecording")) { Text(stringResource(R.string.recording_open)) }
    }
}

@Composable
private fun EventLogCard(viewModel: DebugViewModel) {
    val events by viewModel.events.collectAsStateWithLifecycle()
    Section(R.string.debug_event_log) {
        if (events.isEmpty()) Text(stringResource(R.string.debug_no_events), style = MaterialTheme.typography.bodySmall)
        events.forEach { e ->
            Column(modifier = Modifier.testTag("event_${e.type}")) {
                Text("${e.time}  ${e.type}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                Text(e.details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
        }
    }
}

@Composable
private fun JsProbeCard(viewModel: DebugViewModel) {
    val probeState by viewModel.probeState.collectAsStateWithLifecycle()
    Section(R.string.debug_js_probe) {
        Button(onClick = viewModel::runJsProbe, enabled = probeState != JsProbeUiState.Running, modifier = Modifier.testTag("jsProbeRun")) {
            Text(stringResource(if (probeState == JsProbeUiState.Running) R.string.debug_running else R.string.debug_run))
        }
        (probeState as? JsProbeUiState.Done)?.result?.let { result ->
            Text(
                stringResource(if (result.passed) R.string.debug_probe_passed else R.string.debug_probe_failed),
                style = MaterialTheme.typography.titleSmall,
                color = if (result.passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("jsProbeVerdict"),
            )
            Text(
                stringResource(
                    R.string.debug_probe_details, result.engineVersion, result.hostCallResult, result.loopInterruptAfterMs,
                    result.timeoutBudgetMs, result.memoryError ?: "–",
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            result.failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

/**
 * The test diary (debug builds): the tester taps when they sit down and stand up, as a manual reference log for the
 * measured sitting time.
 */
@Composable
private fun DiaryCard(viewModel: DebugViewModel) {
    val state by viewModel.diaryState.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(Unit) { viewModel.refreshDiary() }
    Section(R.string.debug_diary) {
        Text(stringResource(R.string.debug_diary_hint), style = MaterialTheme.typography.bodySmall)
        val zone = java.time.ZoneId.systemDefault()
        Text(
            state?.let { (s, at) ->
                stringResource(
                    if (s == "SIT") R.string.debug_diary_sitting else R.string.debug_diary_standing,
                    java.time.Instant.ofEpochMilli(at).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)),
                )
            } ?: stringResource(R.string.debug_diary_empty),
            style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("diaryState"),
        )
        EqualWidthRows(maxPerRow = 2) {
            Button(onClick = { viewModel.logDiary("SIT") }, enabled = state?.first != "SIT", modifier = Modifier.testTag("diarySit")) {
                Text(stringResource(R.string.debug_diary_sit))
            }
            Button(onClick = { viewModel.logDiary("STAND") }, enabled = state?.first != "STAND", modifier = Modifier.testTag("diaryStand")) {
                Text(stringResource(R.string.debug_diary_stand))
            }
        }
    }
}

