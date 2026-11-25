package com.yusuaois.stillalive.ui.debug

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yusuaois.stillalive.core.common.AppDispatchers
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.ml.classifier.ModelVariant
import com.yusuaois.stillalive.core.ml.features.FeatureSpec
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.platform.service.SensingService
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.pluginapi.ReminderAction
import com.yusuaois.stillalive.core.pluginapi.ReminderContent
import com.yusuaois.stillalive.core.pluginapi.ReminderRequest
import com.yusuaois.stillalive.core.runtime.CoreCategories
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeEnvironment
import com.yusuaois.stillalive.core.runtime.RuntimeSession
import com.yusuaois.stillalive.core.runtime.SessionState
import com.yusuaois.stillalive.core.scripting.JsEngineProbe
import com.yusuaois.stillalive.core.scripting.JsProbeResult
import com.yusuaois.stillalive.core.sensing.replay.ReplaySpeed
import com.yusuaois.stillalive.demo.DemoReplays
import com.yusuaois.stillalive.di.ApplicationScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import java.util.Locale

sealed interface JsProbeUiState {
    data object Idle : JsProbeUiState
    data object Running : JsProbeUiState
    data class Done(val result: JsProbeResult) : JsProbeUiState
}

data class ScenarioOption(val id: String, val name: LocalizedText, val minutes: Double)

/** Session, replay and posture as shown on the debug page (refreshed at most 4 times per second). */
data class RuntimeInfo(
    val sessionId: Int,
    val realm: Realm,
    val state: SessionState,
    val replay: ReplayInfo?,
    val posture: Posture,
    val activityClass: ActivityClass,
    val confidence: Float,
    val since: String,
    val sensing: Boolean,
    val window: WindowInfo?,
)

data class ReplayInfo(
    val scenario: String,
    val virtualTime: String,
    val speed: ReplaySpeed,
    val progressPercent: Int,
    val playing: Boolean,
    val finished: Boolean,
    val truth: ActivityClass,
)

data class WindowInfo(val end: String, val variant: ModelVariant, val probabilities: List<Pair<ActivityClass, Double>>, val features: List<Pair<String, Double>>)

data class EventLine(val time: String, val type: String, val details: String)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DebugViewModel @Inject constructor(
    private val probe: JsEngineProbe,
    private val dispatchers: AppDispatchers,
    private val controller: RuntimeController,
    private val env: RuntimeEnvironment,
    private val demoReplays: DemoReplays,
    private val appState: AppState,
    private val wallTime: WallTimeSource,
    private val logger: Logger,
    @ApplicationContext private val context: Context,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val time = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
    private val probeStateFlow = MutableStateFlow<JsProbeUiState>(JsProbeUiState.Idle)
    val probeState: StateFlow<JsProbeUiState> = probeStateFlow.asStateFlow()

    private val scenarioId = MutableStateFlow("short_mix")
    private val speed = MutableStateFlow(ReplaySpeed.X60)
    val selectedScenario: StateFlow<String> = scenarioId.asStateFlow()
    val selectedSpeed: StateFlow<ReplaySpeed> = speed.asStateFlow()
    val sensingEnabled: StateFlow<Boolean> = appState.sensingEnabled

    private val scenarioList = MutableStateFlow<List<ScenarioOption>>(emptyList())
    val scenarios: StateFlow<List<ScenarioOption>> = scenarioList.asStateFlow()

    init {
        viewModelScope.launch {
            scenarioList.value = withContext(dispatchers.io) {
                val catalog = env.replayCatalog ?: return@withContext emptyList()
                catalog.scenarioIds.map { id -> catalog.scenario(id).let { ScenarioOption(id, it.name, it.totalMinutes) } }
            }
        }
    }

    private val ticks: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            wallTime.sleep(250.milliseconds)
        }
    }

    val runtime: StateFlow<RuntimeInfo?> = controller.session.flatMapLatest { session ->
        if (session == null) flowOf(null) else channelFlow { ticks.collect { send(info(session)) } }.distinctUntilChanged()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val events: StateFlow<List<EventLine>> = controller.session.flatMapLatest { session ->
        if (session == null) {
            flowOf(emptyList())
        } else {
            channelFlow {
                val recent = ArrayDeque(session.hub.recentEvents(EVENT_LOG_SIZE))
                send(recent.map { line(session, it) })
                session.hub.allEvents().collect { e ->
                    recent.addFirst(e)
                    while (recent.size > EVENT_LOG_SIZE) recent.removeLast()
                    send(recent.map { line(session, it) })
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun selectScenario(id: String) {
        scenarioId.value = id
    }

    fun selectSpeed(value: ReplaySpeed) {
        speed.value = value
        controller.session.value?.replay?.driver?.setSpeed(value)
    }

    fun setLiveSensing(enabled: Boolean) {
        appState.setSensingEnabled(enabled)
        if (enabled) SensingService.start(context, logger)
    }

    /** Starts the selected replay in the application scope, so leaving the screen cannot cancel it halfway. */
    fun startReplay() {
        val scenario = scenarioId.value
        val selected = speed.value
        appScope.launch {
            demoReplays.start(scenario, selected)
            SensingService.start(context, logger)
        }
    }

    fun backToLive() {
        appScope.launch { controller.startLive() }
    }

    fun togglePause() {
        val driver = controller.session.value?.replay?.driver ?: return
        if (driver.state.value.playing) driver.pause() else driver.resume()
    }

    fun seek(by: Duration) {
        val driver = controller.session.value?.replay?.driver ?: return
        driver.seekTo(driver.state.value.virtualNow + by.inWholeMilliseconds)
    }

    private var testCounter = 0

    val debugBuild: Boolean = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private val safetyTestResult = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val safetyTest: kotlinx.coroutines.flow.StateFlow<String?> = safetyTestResult

    /** Starts the safety check's three steps now, [stepMinutes] apart (question → alarm → contact). */
    fun testSafetyCheck(stepMinutes: Int) {
        if (!debugBuild) return
        val session = controller.session.value ?: return
        appScope.launch {
            val args = kotlinx.serialization.json.buildJsonObject { put("stepMinutes", stepMinutes) }
            val result = session.host.invokeAction(
                com.yusuaois.stillalive.feature.safety.SafetyManifest.ID,
                com.yusuaois.stillalive.core.pluginapi.PluginAction(
                    com.yusuaois.stillalive.feature.safety.SafetyIds.ACTION_DEBUG_CHECK, args, com.yusuaois.stillalive.core.pluginapi.ActionOrigin.DEBUG,
                ),
            )
            safetyTestResult.value = when (result) {
                is com.yusuaois.stillalive.core.pluginapi.ActionResult.Failed -> "Not started: ${result.message}"
                else -> "Started: question now, alarm after $stepMinutes min, contact after ${2 * stepMinutes} min (${session.realm})"
            }
        }
    }

    private val diary = kotlinx.coroutines.flow.MutableStateFlow<Pair<String, Long>?>(null)
    val diaryState: kotlinx.coroutines.flow.StateFlow<Pair<String, Long>?> = diary

    fun refreshDiary() {
        val session = controller.session.value?.takeIf { it.realm == com.yusuaois.stillalive.core.runtime.Realm.LIVE } ?: return
        appScope.launch {
            val last = session.hub.events(
                com.yusuaois.stillalive.core.model.query.EventFilter(com.yusuaois.stillalive.core.runtime.CoreIds.TEST_DIARY.value),
                com.yusuaois.stillalive.core.model.query.TimeRange.Today, 1_000,
            ).maxByOrNull { it.at }
            diary.value = last?.let { (it.payload["state"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty() to it.at }
        }
    }

    /** Appends a `core.test_diary` event with [state] (SIT or STAND) now; debug builds, LIVE realm only. */
    fun logDiary(state: String) {
        if (!debugBuild) return
        val session = controller.session.value?.takeIf { it.realm == com.yusuaois.stillalive.core.runtime.Realm.LIVE } ?: return
        appScope.launch {
            val now = session.clock.now()
            session.hub.appendEvent(
                com.yusuaois.stillalive.core.model.data.Event(
                    type = com.yusuaois.stillalive.core.runtime.CoreIds.TEST_DIARY, at = now, source = PluginId.CORE,
                    payload = kotlinx.serialization.json.buildJsonObject { put("state", state) },
                ),
            )
            diary.value = state to now
        }
    }

    fun sendTestNotification() {
        val session = controller.session.value ?: return
        testCounter++
        appScope.launch {
            session.engine.schedule(
                PluginId.CORE,
                ReminderRequest(
                    key = "debug-test-$testCounter", category = CoreCategories.DEBUG.id, priority = Priority.HIGH,
                    content = ReminderContent(
                        LocalizedText.of("Test notification", "Testbenachrichtigung", "测试通知"),
                        LocalizedText.of("Tap a button: the action appears in the event log.", "Tippe auf eine Schaltfläche: die Aktion erscheint im Ereignisprotokoll.", "点一个按钮：操作会显示在事件日志中。"),
                    ),
                    actions = listOf(
                        ReminderAction.Acknowledge("ack", LocalizedText.of("OK", "OK", "知道了")),
                        ReminderAction.Snooze("snooze", LocalizedText.of("In 5 min", "In 5 Min.", "5 分钟后"), 5.minutes),
                    ),
                    expiresAfter = 30.minutes,
                ),
            )
        }
    }

    fun clearToday() {
        val session = controller.session.value ?: return
        appScope.launch { session.clearToday() }
    }

    fun runJsProbe() {
        if (probeStateFlow.value == JsProbeUiState.Running) return
        probeStateFlow.value = JsProbeUiState.Running
        viewModelScope.launch {
            val result = withContext(dispatchers.default) { probe.run(dispatchers.default) }
            Log.i("StillAlive", "JsProbe on Android: passed=${result.passed} $result")
            probeStateFlow.value = JsProbeUiState.Done(result)
        }
    }

    private fun info(session: RuntimeSession): RuntimeInfo {
        val zone = session.clock.zone
        val posture = session.hub.posture().value
        val replay = session.replay?.let { run ->
            val s = run.driver.state.value
            ReplayInfo(
                scenario = run.scenario.id,
                virtualTime = Instant.ofEpochMilli(s.virtualNow).atZone(zone).format(time),
                speed = s.speed,
                progressPercent = (s.progress * 100).toInt(),
                playing = s.playing,
                finished = s.finished,
                truth = run.composed.truthAt(s.frame.coerceAtMost(run.composed.totalFrames - 1)),
            )
        }
        val window = session.sensing.latest.value?.let { w ->
            val names = w.featureNames
            WindowInfo(
                end = Instant.ofEpochMilli(w.end).atZone(zone).format(time),
                variant = w.variant,
                probabilities = w.probabilities.classes.zip(w.probabilities.probabilities),
                features = names.zip(w.features.toList()),
            )
        }
        return RuntimeInfo(
            sessionId = session.id, realm = session.realm, state = session.state.value, replay = replay,
            posture = posture.posture, activityClass = posture.activityClass, confidence = posture.confidence,
            since = Instant.ofEpochMilli(posture.since).atZone(zone).format(time), sensing = posture.sensing, window = window,
        )
    }

    private fun line(session: RuntimeSession, e: Event): EventLine {
        val details = JsonObject(e.payload.filterKeys { it != "context" }).toString().take(160)
        return EventLine(Instant.ofEpochMilli(e.at).atZone(session.clock.zone).format(time), e.type.value, details)
    }

    private companion object {
        const val EVENT_LOG_SIZE = 30
    }
}
