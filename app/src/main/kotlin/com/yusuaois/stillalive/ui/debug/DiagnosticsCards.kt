package com.yusuaois.stillalive.ui.debug

import com.yusuaois.stillalive.core.ui.layout.EqualWidthRows
import com.yusuaois.stillalive.core.ui.layout.ChipLabel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.platform.diagnostics.DeviceCheckTask
import com.yusuaois.stillalive.core.sensing.diagnostics.DeviceCheckReport
import com.yusuaois.stillalive.core.sensing.diagnostics.LongRunSummary
import com.yusuaois.stillalive.core.sensing.diagnostics.SamplingStats
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Device check: sensor list, sampling quality, step-counter latency; exported as JSON. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceCheckCard(viewModel: DiagnosticsViewModel, section: @Composable (Int, @Composable ColumnScope.() -> Unit) -> Unit) {
    val state by viewModel.check.collectAsStateWithLifecycle()
    section(R.string.check_title) {
        Text(stringResource(R.string.check_hint), style = MaterialTheme.typography.bodySmall)
        EqualWidthRows {
            Button(onClick = viewModel::runMotionTest, enabled = state.running == null, modifier = Modifier.testTag("checkMotion")) {
                Text(stringResource(R.string.check_run_motion))
            }
            OutlinedButton(onClick = viewModel::runStepTest, enabled = state.running == null, modifier = Modifier.testTag("checkSteps")) {
                Text(stringResource(R.string.check_run_steps))
            }
            OutlinedButton(onClick = viewModel::shareCheck, enabled = state.file != null, modifier = Modifier.testTag("checkShare")) {
                Text(stringResource(R.string.recording_share))
            }
        }
        when (state.running) {
            DeviceCheckTask.MOTION -> Running(stringResource(R.string.check_running_motion))
            DeviceCheckTask.STEPS -> Running(stringResource(R.string.check_running_steps))
            null -> Unit
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        state.report?.let { report ->
            HorizontalDivider()
            Mono(checkLines(report))
            state.file?.let { Text(it.name, style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("checkFile")) }
        }
    }
}

/** Long-run test: live sensing with the screen off, interruptions and battery drain per hour. */
@Composable
fun LongRunCard(viewModel: DiagnosticsViewModel, section: @Composable (Int, @Composable ColumnScope.() -> Unit) -> Unit) {
    val active by viewModel.longRunActive.collectAsStateWithLifecycle()
    val last by viewModel.longRunReport.collectAsStateWithLifecycle()
    val wakeLock by viewModel.wakeLock.collectAsStateWithLifecycle()
    val live by viewModel.liveSensing.collectAsStateWithLifecycle()
    section(R.string.longrun_title) {
        Text(stringResource(R.string.longrun_hint), style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = wakeLock, onCheckedChange = viewModel::setWakeLock, modifier = Modifier.testTag("wakeLock"))
            Text(stringResource(R.string.longrun_wake_lock), style = MaterialTheme.typography.bodyMedium)
        }
        val current = active
        if (current == null) {
            Button(onClick = viewModel::startLongRun, enabled = live, modifier = Modifier.testTag("longRunStart")) { Text(stringResource(R.string.longrun_start)) }
            if (!live) Text(stringResource(R.string.longrun_needs_live), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        } else {
            val battery = current.last?.batteryPercent?.let { String.format(Locale.ROOT, "%.0f %%", it) } ?: "–"
            Text(
                pluralStringResource(R.plurals.longrun_running, current.heartbeats, clock(current.startedAt), current.heartbeats, battery),
                modifier = Modifier.testTag("longRunStatus"),
            )
            Button(onClick = viewModel::stopLongRun, enabled = live, modifier = Modifier.testTag("longRunStop")) { Text(stringResource(R.string.longrun_stop)) }
            if (!live) Text(stringResource(R.string.longrun_needs_live), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        last?.let { (file, report) ->
            HorizontalDivider()
            Mono(longRunLines(report.summary))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(file.name, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = viewModel::shareLongRun, modifier = Modifier.testTag("longRunShare")) { Text(stringResource(R.string.recording_share)) }
            }
        }
    }
}

@Composable
private fun Running(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("checkRunning"))
    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
}

@Composable
private fun Mono(lines: List<String>) {
    lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
}

private fun clock(epochMs: Long): String = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))

private fun f(value: Double?, digits: Int = 1): String = value?.let { String.format(Locale.ROOT, "%.${digits}f", it) } ?: "–"

/** Technical summary of the check (the full data are in the JSON file). */
private fun checkLines(r: DeviceCheckReport): List<String> = buildList {
    add("${r.device.manufacturer} ${r.device.model} · Android ${r.device.androidRelease} (API ${r.device.sdk})")
    add(r.device.buildDisplay)
    fun sensor(typeName: String) = r.sensors.firstOrNull { it.typeName == typeName && !it.wakeUp } ?: r.sensors.firstOrNull { it.typeName == typeName }
    listOf("android.sensor.accelerometer" to "acc", "android.sensor.gyroscope" to "gyro", "android.sensor.step_counter" to "steps", "android.sensor.step_detector" to "detector")
        .forEach { (type, label) ->
            val s = sensor(type)
            add(
                if (s == null) "$label: none"
                else "$label: ${s.name} · ${s.maxRateHz?.let { "${f(it, 0)} Hz · " } ?: ""}FIFO ${s.fifoReservedEvents}/${s.fifoMaxEvents} · ${if (s.wakeUp) "wake-up" else "non-wake-up"}",
            )
        }
    add("wake-up accelerometer: ${if (r.hasWakeUpAccelerometer) "yes" else "no"}")
    add("battery optimisation: ${if (r.power.ignoringBatteryOptimizations) "off (unrestricted)" else "on"} · bucket ${r.power.standbyBucket ?: "–"} · restricted ${r.power.backgroundRestricted ?: "–"}")
    r.motionTest?.let { m ->
        add("— 60 s sampling (screen ${if (m.screenOnAtStart) "on" else "off"})")
        m.acc?.let { add("acc " + sampling(it)) }
        m.gyro?.let { add("gyro " + sampling(it)) }
    }
    r.stepTest?.let { t ->
        val s = t.stats
        add("— step test ${f(s.durationS, 0)} s")
        add("counter +${s.counterSteps ?: "–"} steps in ${s.counterEvents} events · detector ${s.detectorSteps ?: "–"} steps")
        add("update every ${f(s.updateIntervalP50S)} s (max ${f(s.updateIntervalMaxS)}) · delivery p95 ${f(s.deliveryDelayP95Ms, 0)} ms")
        add("first step → first update ${f(s.firstStepToFirstUpdateS)} s · last step → final ${f(s.lastStepToFinalUpdateS)} s")
        s.walkingRule?.let { w -> add("rule ≥${w.threshold}/${w.windowS} s: onset +${f(w.onsetDelayS)} s, offset +${f(w.offsetDelayS)} s") }
    }
}

private fun sampling(s: SamplingStats) =
    "${f(s.meanRateHz)} Hz · Δt p50 ${f(s.intervalP50Ms)} / p95 ${f(s.intervalP95Ms)} / max ${f(s.intervalMaxMs)} ms · gaps ${s.gaps} · " +
        "${if (s.monotonic) "monotonic" else "${s.nonIncreasing} non-increasing"} · delay p95 ${f(s.deliveryDelayP95Ms, 0)} ms"

private fun longRunLines(s: LongRunSummary): List<String> = buildList {
    add("${clock(s.startedAt)}–${clock(s.endedAt)} · ${f(s.durationH, 2)} h · wake lock ${s.wakeLock ?: "mixed"}")
    add("sensing ${f(s.sensingCoverage * 100, 2)} % · ${s.interruptionCount} interruptions, ${f(s.interruptionTotalS, 0)} s (longest ${f(s.longestInterruptionS, 0)} s)")
    add("screen off ${s.screenOffShare?.let { f(it * 100, 0) + " %" } ?: "–"} · deep sleep ${s.deepSleepShare?.let { f(it * 100, 1) + " %" } ?: "–"} · process starts ${s.processStarts}")
    add("heartbeats ${s.heartbeats}, late ${s.lateHeartbeats} (max ${f(s.maxHeartbeatDelayS, 0)} s)")
    add("battery ${f(s.batteryStartPercent, 0)} → ${f(s.batteryEndPercent, 0)} % · ${f(s.batteryPercentPerHour, 2)} %/h · ${f(s.mahPerHour, 0)} mAh/h" + if (s.pluggedDuringTest) " · PLUGGED IN" else "")
}
