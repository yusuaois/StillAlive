package com.yusuaois.stillalive.core.testing

import com.yusuaois.stillalive.core.common.time.VirtualClock
import com.yusuaois.stillalive.core.ml.classifier.LogRegClassifier
import com.yusuaois.stillalive.core.ml.classifier.LogRegModelFile
import com.yusuaois.stillalive.core.ml.classifier.ModelVariant
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.pluginapi.PluginFactory
import com.yusuaois.stillalive.core.pluginhost.InMemoryDashboardStore
import com.yusuaois.stillalive.core.pluginhost.InMemoryPluginEnablementStore
import com.yusuaois.stillalive.core.pluginhost.InMemorySettingsStore
import com.yusuaois.stillalive.core.runtime.InMemoryRealmStoresFactory
import com.yusuaois.stillalive.core.runtime.RealmStoresFactory
import com.yusuaois.stillalive.core.runtime.ReplayCatalog
import com.yusuaois.stillalive.core.runtime.ReplayRequest
import com.yusuaois.stillalive.core.runtime.ReplaySource
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeEnvironment
import com.yusuaois.stillalive.core.runtime.RuntimeSession
import com.yusuaois.stillalive.core.runtime.ScriptService
import com.yusuaois.stillalive.core.runtime.history.DemoHistoryConfig
import com.yusuaois.stillalive.core.scripting.InMemoryScriptLogStore
import com.yusuaois.stillalive.core.scripting.InMemoryScriptStore
import com.yusuaois.stillalive.core.runtime.history.HistorySimulator
import com.yusuaois.stillalive.core.runtime.timeline.PostureTimeline
import com.yusuaois.stillalive.core.sensing.pipeline.ClassifierPipeline
import com.yusuaois.stillalive.core.sensing.pipeline.SensingPipeline
import com.yusuaois.stillalive.core.sensing.replay.ReplayLibrary
import com.yusuaois.stillalive.core.sensing.replay.Scenario
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A complete runtime on virtual time for JVM tests: the real [RuntimeController], sessions, DataHub, ReminderEngine
 * and PluginHost, with in-memory stores, a fake presenter and the test scheduler of [scope]. Posture is fed with the
 * posture-timeline DSL through the same write path as the sensing pipeline.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TestRuntime(
    val scope: TestScope,
    plugins: List<PluginFactory> = emptyList(),
    liveStart: Long = at("2026-11-21T08:00"),
    val zone: ZoneId = BERLIN,
    capabilities: Map<Capability, CapabilityStatus> = ALL_GRANTED,
    val storage: RealmStoresFactory = InMemoryRealmStoresFactory(),
    historySimulator: HistorySimulator? = null,
    replayCatalog: ReplayCatalog? = null,
    pipelineFactory: () -> SensingPipeline = TestAssets::pipeline,
    contacts: com.yusuaois.stillalive.core.pluginapi.ContactChannel = com.yusuaois.stillalive.core.pluginapi.NoContactChannel,
    randomSeed: Long = 2026L,
) {
    val liveClock = VirtualClock(liveStart, zone)
    val wall = ManualWallTime()
    val presenter = FakeNotificationPresenter()
    val settings = InMemorySettingsStore()
    val dashboard = InMemoryDashboardStore()
    val enablement = InMemoryPluginEnablementStore()
    val capabilities = MutableStateFlow(capabilities)
    val logger = RecordingLogger()
    val scripts = InMemoryScriptStore()
    val scriptLogs = InMemoryScriptLogStore()
    private var ids = 0

    val env = RuntimeEnvironment(
        storage = storage, plugins = { plugins }, settingsStore = settings, dashboard = dashboard, enablement = enablement,
        capabilities = this.capabilities, presenter = presenter, liveClock = liveClock, zone = { zone },
        pipelineFactory = { pipelineFactory() }, modelId = { "activity_v1" }, replayCatalog = replayCatalog,
        dispatchers = TestDispatchers(StandardTestDispatcher(scope.testScheduler)), wallTime = wall, logger = logger,
        idGenerator = { "r${++ids}" }, historySimulator = historySimulator, scripts = scripts, scriptLogs = scriptLogs, contacts = contacts,
        replayRandomSeed = randomSeed, liveRandomSeed = randomSeed,
    )

    val controller = RuntimeController(env, scope.backgroundScope)

    val scriptService = ScriptService(env, controller)

    val session: RuntimeSession get() = controller.session.value ?: error("No session running")
    val clock: VirtualClock get() = session.clock as VirtualClock

    suspend fun startLive(): RuntimeSession = controller.startLive().also { scope.runCurrent() }

    suspend fun startSynthetic(start: Long, history: DemoHistoryConfig? = null): RuntimeSession =
        controller.startReplay(ReplayRequest(ReplaySource.Synthetic(start), history)).also { scope.runCurrent() }

    /** Advances the session clock to [target] in [step]s (and wall time along), running due coroutines after each step. */
    fun advanceTo(target: Long, step: Duration = 1.seconds) {
        val c = clock
        while (c.now() < target) {
            c.advanceTo(minOf(target, c.now() + step.inWholeMilliseconds))
            scope.runCurrent()
            wall.advanceBy(step)
            scope.runCurrent()
        }
        scope.runCurrent()
    }

    fun advanceBy(duration: Duration, step: Duration = 1.seconds) = advanceTo(clock.now() + duration.inWholeMilliseconds, step)

    /** Plays [timeline] into the current session: each span is recorded at its start, time runs through it. */
    suspend fun play(timeline: PostureTimeline, step: Duration = 1.seconds) {
        for (span in timeline.spans) {
            if (clock.now() < span.start) advanceTo(span.start, step)
            session.recorder.record(span.start, span.activity, span.posture, span.confidence)
            scope.runCurrent()
            advanceTo(span.end, step)
        }
    }

    suspend fun events(type: String, range: TimeRange = TimeRange.Today, limit: Int = 100_000): List<Event> =
        session.hub.events(EventFilter(type), range, limit)

    companion object {
        val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")
        val ALL_GRANTED: Map<Capability, CapabilityStatus> = Capability.entries.associateWith { CapabilityStatus.GRANTED }

        /** `at("2026-11-21T09:30")` in Europe/Berlin. */
        fun at(localDateTime: String, zone: ZoneId = BERLIN): Long =
            LocalDateTime.parse(localDateTime).atZone(zone).toInstant().toEpochMilli()
    }
}

/** The shipped app assets (replay data, scenarios, model), located through the `stillalive.assetsDir` property. */
object TestAssets {
    val dir: File by lazy {
        File(requireNotNull(System.getProperty("stillalive.assetsDir")) { "System property stillalive.assetsDir is not set for this test task" })
    }

    private val model by lazy { LogRegModelFile.parse(File(dir, "models/activity_v1.json").readText()) }

    fun pipeline(): SensingPipeline = ClassifierPipeline(LogRegClassifier(model, ModelVariant.FULL), LogRegClassifier(model, ModelVariant.ACC_ONLY))

    val replayCatalog: ReplayCatalog = object : ReplayCatalog {
        private val library by lazy {
            File(dir, "replay/samples.bin").inputStream().use { ReplayLibrary.load(File(dir, "replay/index.json").readText(), it) }
        }
        override val scenarioIds: List<String>
            get() = File(dir, "replay/scenarios").listFiles { f -> f.extension == "json" }.orEmpty().map { it.nameWithoutExtension }.sorted()
        override fun library(): ReplayLibrary = library
        override fun scenario(id: String): Scenario = Scenario.parse(File(dir, "replay/scenarios/$id.json").readText())
    }
}
