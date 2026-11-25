package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.common.AppDispatchers
import com.yusuaois.stillalive.core.common.TrackedDispatchers
import com.yusuaois.stillalive.core.common.time.VirtualClock
import com.yusuaois.stillalive.core.datahub.DataCatalog
import com.yusuaois.stillalive.core.datahub.DataHub
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.notify.NoWakeup
import com.yusuaois.stillalive.core.notify.ReminderEngine
import com.yusuaois.stillalive.core.notify.SwitchablePresenter
import com.yusuaois.stillalive.core.pluginapi.SettingsValues
import com.yusuaois.stillalive.core.pluginapi.UserProfile
import com.yusuaois.stillalive.core.pluginapi.SessionRealm
import com.yusuaois.stillalive.core.pluginhost.PluginHost
import com.yusuaois.stillalive.core.pluginhost.PluginState
import com.yusuaois.stillalive.core.runtime.history.DemoHistoryConfig
import com.yusuaois.stillalive.core.runtime.history.HistoryReport
import com.yusuaois.stillalive.core.sensing.replay.ComposedScenario
import com.yusuaois.stillalive.core.sensing.replay.ReplayDriver
import com.yusuaois.stillalive.core.sensing.replay.Scenario
import com.yusuaois.stillalive.core.datahub.query.QueryEngine
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.sensing.source.SensorSource
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.minutes

/** A scenario replay attached to a REPLAY session. */
class ReplayRun(val scenario: Scenario, val composed: ComposedScenario, val startEpochMs: Long, val driver: ReplayDriver)

/**
 * Everything that lives on one timeline: clock, the stores of one realm, DataHub, ReminderEngine, PluginHost and the
 * sensing bridge. Lifecycle: CREATED, STARTING, (PRE_ROLL), RUNNING, STOPPING, STOPPED.
 */
class RuntimeSession internal constructor(
    val id: Int,
    val realm: Realm,
    val clock: Clock,
    private val storage: RealmStorage,
    private val env: RuntimeEnvironment,
    parentScope: CoroutineScope,
    val replay: ReplayRun?,
) {
    private val stateFlow = MutableStateFlow(SessionState.CREATED)
    val state: StateFlow<SessionState> = stateFlow.asStateFlow()

    internal val dispatchers: AppDispatchers =
        if (realm == Realm.REPLAY) TrackedDispatchers(env.dispatchers, serialized = true) else env.dispatchers

    val scope = CoroutineScope(
        SupervisorJob(parentScope.coroutineContext[Job]) + dispatchers.default +
            CoroutineExceptionHandler { _, e -> env.logger.error(TAG, "session $id: uncaught", e) },
    )

    /**
     * Waits until every task this session's components started has run. REPLAY dispatchers count in-flight work and run
     * one task at a time, so the pre-roll advances deterministically; LIVE returns at once.
     */
    suspend fun awaitQuiescence() {
        (dispatchers as? TrackedDispatchers)?.awaitIdle()
    }

    private val coreSettings: StateFlow<SettingsValues> = env.settingsStore.observe(PluginId.CORE)
        .map(CoreSettings::values)
        .stateIn(scope, SharingStarted.Eagerly, CoreSettings.defaults)

    val profile: StateFlow<UserProfile> = coreSettings.map(CoreSettings::profile)
        .stateIn(scope, SharingStarted.Eagerly, CoreSettings.profile(CoreSettings.defaults))

    val catalog = DataCatalog().also(CoreCatalog::registerInto)
    val hub = DataHub(clock, catalog, storage.stores, { profile.value.awake }, env.wallTime)

    val presenter = SwitchablePresenter(env.presenter)

    val host: PluginHost
    val engine: ReminderEngine = ReminderEngine(
        clock = clock, hub = hub, presenter = presenter,
        settings = { CoreSettings.policy(coreSettings.value) },
        categories = { host.reminderCategory(it) ?: CoreCategories.find(it) },
        actionRouter = { plugin, action -> host.invokeAction(plugin, action) },
        realm = realm.name, idGenerator = env.idGenerator, store = storage.pendingReminders,
        wakeup = if (realm == Realm.LIVE) env.liveWakeup else NoWakeup,
        subText = if (realm == Realm.REPLAY) DEMO_DATA else null,
    )

    init {
        host = PluginHost(
            clock = clock, hub = hub, engine = engine, settingsStore = env.settingsStore, keyValues = storage.keyValues,
            dashboard = env.dashboard, enablement = env.enablement, capabilities = env.capabilities, profile = profile,
            dispatchers = dispatchers, wallTime = env.wallTime, logger = env.logger, sessionScope = scope,
            realm = if (realm == Realm.REPLAY) SessionRealm.REPLAY else SessionRealm.LIVE,
            contacts = env.contacts,
            randomSeed = if (realm == Realm.REPLAY) env.replayRandomSeed else env.liveRandomSeed,
        )
    }

    val recorder = ActivityRecorder(hub)
    val liveness = LivenessTracker(hub)
    val sensing = SensingBridge({ env.pipelineFactory(realm) }, recorder, hub)
    private val scripts = ScriptSync(this, env)
    private val pipelineDispatcher = env.dispatchers.serial("pipeline-$id")
    private val coreStorage = storage.keyValues.forPlugin(PluginId.CORE)
    private var sourceJob: Job? = null
    private var liveSourceJob: Job? = null

    /**
     * Attaches a live sensor source (LIVE realm, `SensingService`): batches are processed on the session's pipeline
     * dispatcher; when the source ends or the returned job is cancelled, the activity segments are closed at the last
     * frame. One source at a time — attaching another one replaces it.
     */
    fun attachSource(source: SensorSource): Job {
        check(realm == Realm.LIVE) { "Live sources belong to the LIVE realm" }
        val previous = liveSourceJob
        return scope.launch(pipelineDispatcher) {
            previous?.cancelAndJoin()
            sensing.begin(source.channels, source.unavailable, clock.now())
            try {
                source.start().collect { sensing.accept(it) }
            } finally {
                withContext(NonCancellable) { sensing.stop(clock.now()) }
            }
        }.also { liveSourceJob = it }
    }

    /** Debug page "clear today": deletes today's data of this realm (open segments stay) and records it. */
    suspend fun clearToday() {
        val (from, to) = QueryEngine.resolve(TimeRange.Today, null, clock.now(), clock.zone)
        hub.clear(from, to)
        hub.appendEvent(
            Event(
                type = CoreIds.DATA_CLEARED, at = clock.now(), source = PluginId.CORE,
                payload = buildJsonObject {
                    put("from", from)
                    put("to", to)
                },
            ),
        )
    }

    var history: HistoryReport? = null
        private set

    var demoHistory: DemoHistoryConfig? = null
        private set

    private val preRollProgressFlow = MutableStateFlow(0f)

    val preRollProgress: StateFlow<Float> = preRollProgressFlow.asStateFlow()

    internal fun reportPreRollProgress(fraction: Float) {
        preRollProgressFlow.value = fraction.coerceIn(0f, 1f)
    }

    internal suspend fun start(demoHistory: DemoHistoryConfig?, until: Long?) {
        check(stateFlow.value == SessionState.CREATED) { "Session $id was already started" }
        stateFlow.value = SessionState.STARTING
        if (realm == Realm.LIVE) recoverAfterProcessDeath()
        engine.restore()
        liveness.start(scope)
        host.start(env.plugins())
        val simulator = env.historySimulator
        val preRoll = realm == Realm.REPLAY && demoHistory != null && demoHistory.days > 0 && simulator != null && until != null
        if (!preRoll) scripts.apply(env.scripts.scripts.value)
        host.currentStatuses.filter { it.state != PluginState.RUNNING && it.state != PluginState.DEGRADED }
            .forEach { engine.cancelAll(it.manifest.id) }
        presenter.ensureChannels(host.categories + CoreCategories.ALL)
        engine.start(scope)

        if (preRoll) {
            this.demoHistory = demoHistory
            stateFlow.value = SessionState.PRE_ROLL
            env.settingsStore.observe(PluginId.CORE).first()
            awaitQuiescence()
            val from = clock.now()
            val report = try {
                simulator.preRoll(this, demoHistory, until)
            } finally {
                presenter.switchTo(env.presenter)
            }
            history = report
            reportPreRollProgress(1f)
            hub.appendEvent(
                Event(
                    type = CoreIds.HISTORY_GENERATED, at = until, source = PluginId.CORE,
                    payload = buildJsonObject {
                        put("days", demoHistory.days)
                        put("seed", demoHistory.seed)
                        put("template", demoHistory.template.id)
                        put("from", from)
                        put("to", until)
                    },
                ),
            )
        }
        if (until != null && clock is VirtualClock && clock.now() < until) clock.advanceTo(until)
        if (preRoll) scripts.apply(env.scripts.scripts.value)
        scope.launch { env.scripts.scripts.collect { scripts.apply(it) } }

        hub.appendEvent(
            Event(
                type = CoreIds.SESSION_STARTED, at = clock.now(), source = PluginId.CORE,
                payload = buildJsonObject {
                    put("realm", realm.name)
                    put("source", if (replay != null) "replay" else if (realm == Realm.LIVE) "android" else "synthetic")
                    replay?.let {
                        put("scenario", it.scenario.id)
                        put("speed", it.driver.state.value.speed.factor)
                        put("gyro", true)
                        put("steps", false)
                    }
                    put("modelId", env.modelId(realm))
                    demoHistory?.let {
                        put("demoHistoryDays", it.days)
                        put("seed", it.seed)
                    }
                },
            ),
        )
        if (realm == Realm.LIVE) startHeartbeat()
        replay?.let { run ->
            sourceJob = scope.launch(pipelineDispatcher) {
                run.driver.run { frames -> sensing.accept(frames) }
                sensing.stop(run.driver.endEpochMs)
            }
        }
        stateFlow.value = SessionState.RUNNING
    }

    /**
     * Stops the session (realm switch, app shutdown): source, open segments (closed at the watermark), plugins,
     * visible notifications; then the storage is released.
     */
    internal suspend fun stop(reason: String) {
        if (stateFlow.value == SessionState.STOPPED || stateFlow.value == SessionState.STOPPING) return
        stateFlow.value = SessionState.STOPPING
        sourceJob?.cancelAndJoin()
        liveSourceJob?.cancelAndJoin()
        val watermark = clock.now()
        withContext(pipelineDispatcher) { sensing.stop(watermark) }
        host.stopAll()
        engine.shutdown(reason)
        storage.stores.segments.allOpen().forEach { hub.setState(it.state, null, maxOf(watermark, it.start)) }
        hub.appendEvent(Event(type = CoreIds.SESSION_STOPPED, at = watermark, source = PluginId.CORE, payload = buildJsonObject { put("reason", reason) }))
        if (realm == Realm.LIVE) coreStorage.set(HEARTBEAT, JsonPrimitive(watermark))
        scope.cancel()
        storage.close()
        stateFlow.value = SessionState.STOPPED
    }

    /** LIVE only: segments left open by a killed process are closed at the last heartbeat. */
    private suspend fun recoverAfterProcessDeath() {
        val heartbeat = (coreStorage.get(HEARTBEAT) as? JsonPrimitive)?.longOrNull
        storage.stores.segments.allOpen().forEach { segment ->
            hub.setState(segment.state, null, maxOf(heartbeat ?: segment.start, segment.start))
        }
    }

    private fun startHeartbeat() = scope.launch {
        clock.ticks(1.minutes).collect { coreStorage.set(HEARTBEAT, JsonPrimitive(it)) }
    }

    override fun toString(): String = "RuntimeSession($id, $realm, ${stateFlow.value})"

    companion object {
        private const val TAG = "runtime"
        private const val HEARTBEAT = "heartbeat"
        val DEMO_DATA = LocalizedText.of("Demo data", "Demodaten", "演示数据")
    }
}
