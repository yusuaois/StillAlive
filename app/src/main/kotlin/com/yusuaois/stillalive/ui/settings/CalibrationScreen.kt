package com.yusuaois.stillalive.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.ml.v2.CalibrationFailure
import com.yusuaois.stillalive.core.ml.v2.CalibrationResult
import com.yusuaois.stillalive.core.ml.v2.PersonalCalibration
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.platform.recording.CuePlayer
import com.yusuaois.stillalive.core.runtime.CoreSettings
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeEnvironment
import com.yusuaois.stillalive.core.sensing.pipeline.CalibrationProtocol
import com.yusuaois.stillalive.core.sensing.pipeline.WindowResult
import com.yusuaois.stillalive.core.sensing.recording.LabelTimeline
import com.yusuaois.stillalive.core.sensing.recording.ProtocolCue
import com.yusuaois.stillalive.core.sensing.recording.ProtocolPhase
import com.yusuaois.stillalive.core.sensing.recording.ProtocolRunner
import com.yusuaois.stillalive.di.ApplicationScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.acos

/** The calibration as shown on screen. */
sealed interface CalibrationUi {
    data object Intro : CalibrationUi

    /** Live sensing is off or a replay runs: the calibration needs the live pipeline. */
    data object NeedsLiveSensing : CalibrationUi
    data class Running(val stepIndex: Int, val preparing: Boolean, val remainingMs: Long) : CalibrationUi
    data class Done(val result: CalibrationResult, val saved: Boolean = false) : CalibrationUi
}

/**
 * Runs [CalibrationProtocol] on the live session: cues on the injected clock, the live pipeline's windows collected in
 * memory, and on "Save" only the result goes to the core settings, where the live pipeline picks the threshold up.
 */
@HiltViewModel
class CalibrationViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val env: RuntimeEnvironment,
    private val controller: RuntimeController,
    private val clock: Clock,
    private val logger: Logger,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    private val state = MutableStateFlow<CalibrationUi>(CalibrationUi.Intro)
    val ui: StateFlow<CalibrationUi> = state.asStateFlow()
    private var job: Job? = null
    private var player: CuePlayer? = null

    fun start() {
        val session = controller.session.value
        if (session == null || session.realm != Realm.LIVE || !session.recorder.isSensing) {
            state.value = CalibrationUi.NeedsLiveSensing
            return
        }
        job?.cancel()
        val runner = ProtocolRunner(CalibrationProtocol.protocol, LabelTimeline(0))
        val windows = mutableListOf<WindowResult>()
        val cues = CuePlayer(context, logger).also { it.open(voiceEnabled = true) }
        player = cues
        job = appScope.launch {
            val collector = launch {
                session.sensing.latest.filterNotNull().collect { w -> if (windows.lastOrNull()?.end != w.end) windows += w }
            }
            runner.start(clock.now()).forEach(cues::play)
            while (isActive) {
                publish(runner)
                val deadline = runner.nextDeadline() ?: break
                val next = minOf(deadline, clock.now() + 1_000)
                clock.awaitUntil(next)
                val played = runner.advance(clock.now())
                played.forEach(cues::play)
                if (played.any { it is ProtocolCue.Finished }) break
            }
            collector.cancel()
            cues.closeWhenIdle()
            val result = CalibrationProtocol.evaluate(runner.progress(clock.now()).segments, windows, clock.now(), env.modelId(Realm.LIVE))
            logger.info(TAG, "Calibration: $result from ${windows.size} windows")
            state.value = CalibrationUi.Done(result)
        }
    }

    private fun publish(runner: ProtocolRunner) {
        val p = runner.progress(clock.now())
        if (!p.finished) state.value = CalibrationUi.Running(p.stepIndex, p.phase == ProtocolPhase.PREPARE, p.remainingMs)
    }

    fun cancel() {
        job?.cancel()
        player?.closeWhenIdle()
        state.value = CalibrationUi.Intro
    }

    fun save() {
        val done = state.value as? CalibrationUi.Done ?: return
        val ok = done.result as? CalibrationResult.Ok ?: return
        appScope.launch { env.settingsStore.set(PluginId.CORE, CoreSettings.ACTIVITY_CALIBRATION, CoreSettings.encode(ok.calibration)) }
        state.value = done.copy(saved = true)
    }

    /** Leaves a running calibration going (phone in the pocket); an unsaved result is lost with the view model. */
    override fun onCleared() {
    }

    private companion object {
        const val TAG = "calibration"
    }
}

/** Degrees between the long axis and the vertical for a |cos| threshold, for display. */
internal fun thresholdDegrees(cos: Double): Long = Math.round(Math.toDegrees(acos(cos.coerceIn(0.0, 1.0))))

@Composable
fun CalibrationScreen(onDone: () -> Unit, viewModel: CalibrationViewModel = hiltViewModel()) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("calibration"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (val s = ui) {
            CalibrationUi.Intro -> {
                Text(stringResource(R.string.calibration_intro), style = MaterialTheme.typography.bodyMedium)
                CalibrationProtocol.protocol.steps.forEachIndexed { i, step ->
                    Text("${i + 1}. ${step.label.resolve(language)} — ${step.seconds} s", style = MaterialTheme.typography.bodyMedium)
                }
                Button(onClick = viewModel::start, modifier = Modifier.testTag("calibration_start")) { Text(stringResource(R.string.calibration_start)) }
            }
            CalibrationUi.NeedsLiveSensing -> {
                Text(stringResource(R.string.calibration_needs_live), style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onDone) { Text(stringResource(R.string.calibration_back)) }
            }
            is CalibrationUi.Running -> {
                val step = CalibrationProtocol.protocol.steps[s.stepIndex]
                Text(
                    if (s.preparing) stringResource(R.string.calibration_next, step.label.resolve(language)) else step.label.resolve(language),
                    style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("calibration_step"),
                )
                Text(step.instruction.resolve(language), style = MaterialTheme.typography.bodyLarge)
                Text("${(s.remainingMs + 999) / 1000} s", style = MaterialTheme.typography.displaySmall)
                Text(stringResource(R.string.calibration_running_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = viewModel::cancel) { Text(stringResource(R.string.calibration_cancel)) }
            }
            is CalibrationUi.Done -> when (val r = s.result) {
                is CalibrationResult.Ok -> {
                    CalibrationSummary(r.calibration)
                    if (s.saved) {
                        Text(stringResource(R.string.calibration_saved), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("calibration_saved"))
                        Button(onClick = onDone) { Text(stringResource(R.string.calibration_back)) }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = viewModel::save, modifier = Modifier.testTag("calibration_save")) { Text(stringResource(R.string.calibration_save)) }
                            OutlinedButton(onClick = onDone) { Text(stringResource(R.string.calibration_discard)) }
                        }
                    }
                }
                is CalibrationResult.Failed -> {
                    Text(stringResource(R.string.calibration_failed), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(
                            when (r.reason) {
                                CalibrationFailure.TOO_FEW_WINDOWS -> R.string.calibration_failed_windows
                                CalibrationFailure.NO_SEPARATION -> R.string.calibration_failed_separation
                                CalibrationFailure.NO_WALKING -> R.string.calibration_failed_walking
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("calibration_failed"),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = viewModel::start) { Text(stringResource(R.string.calibration_retry)) }
                        OutlinedButton(onClick = onDone) { Text(stringResource(R.string.calibration_back)) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CalibrationSummary(c: PersonalCalibration) {
    Text(stringResource(R.string.calibration_result_title), style = MaterialTheme.typography.titleMedium)
    Text(
        stringResource(R.string.calibration_result_threshold, thresholdDegrees(c.sitThreshold), thresholdDegrees(c.standIncl), thresholdDegrees(c.sitIncl)),
        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("calibration_threshold"),
    )
    Text(
        stringResource(R.string.calibration_result_walking, String.format(LocalConfiguration.current.locales[0], "%.1f", c.walkingIntensity), Math.round(100 * c.walkingShare)),
        style = MaterialTheme.typography.bodyMedium,
    )
}
