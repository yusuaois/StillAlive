package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.common.time.VirtualClock
import com.yusuaois.stillalive.core.runtime.history.DemoHistoryConfig
import com.yusuaois.stillalive.core.sensing.replay.ReplayDriver
import com.yusuaois.stillalive.core.sensing.replay.ReplaySpeed
import com.yusuaois.stillalive.core.sensing.replay.ScenarioComposer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate

/** Where the data of a REPLAY session come from. */
sealed interface ReplaySource {
    /** A scenario from the replay catalog, played on [date] (default: today in the user's zone). */
    data class ScenarioReplay(val scenarioId: String, val date: LocalDate? = null, val speed: ReplaySpeed = ReplaySpeed.X60) : ReplaySource

    /** No sensor data: the caller feeds the session's [ActivityRecorder] (posture-timeline DSL, tests). */
    data class Synthetic(val start: Long) : ReplaySource
}

data class ReplayRequest(val source: ReplaySource, val demoHistory: DemoHistoryConfig? = null)

/**
 * Process-wide owner of the current [RuntimeSession]. A realm switch stops the current session completely before the
 * next one starts; every replay run starts from empty data. UI, service and receivers observe [session].
 */
class RuntimeController(private val env: RuntimeEnvironment, private val appScope: CoroutineScope) {
    private val mutex = Mutex()
    private val current = MutableStateFlow<RuntimeSession?>(null)
    private var nextId = 1

    val session: StateFlow<RuntimeSession?> = current.asStateFlow()

    suspend fun startLive(): RuntimeSession = switchTo(Realm.LIVE, "start_live") { id, storage ->
        RuntimeSession(id, Realm.LIVE, env.liveClock, storage, env, appScope, replay = null) to Start(null, null)
    }

    suspend fun startReplay(request: ReplayRequest): RuntimeSession = switchTo(Realm.REPLAY, "start_replay") { id, storage ->
        val zone = env.zone()
        when (val source = request.source) {
            is ReplaySource.Synthetic -> {
                val clockStart = historyStart(source.start, request.demoHistory)
                RuntimeSession(id, Realm.REPLAY, VirtualClock(clockStart, zone), storage, env, appScope, replay = null) to
                    Start(request.demoHistory, source.start)
            }
            is ReplaySource.ScenarioReplay -> {
                val catalog = requireNotNull(env.replayCatalog) { "No replay catalog available" }
                val scenario = catalog.scenario(source.scenarioId)
                val date = source.date ?: Instant.ofEpochMilli(env.liveClock.now()).atZone(zone).toLocalDate()
                val start = scenario.startEpochMs(date, zone)
                val clock = VirtualClock(historyStart(start, request.demoHistory), zone)
                val composed = ScenarioComposer(catalog.library()).compose(scenario)
                var session: RuntimeSession? = null
                val driver = ReplayDriver(composed, start, clock, env.wallTime, source.speed, settle = { session?.awaitQuiescence() })
                RuntimeSession(id, Realm.REPLAY, clock, storage, env, appScope, ReplayRun(scenario, composed, start, driver))
                    .also { session = it } to Start(request.demoHistory, start)
            }
        }
    }

    /** Back to the live realm (from the debug page). */
    suspend fun stopReplay(): RuntimeSession = startLive()

    /** The current session as soon as it is RUNNING — for receivers and workers that may have just started the process. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun awaitRunning(): RuntimeSession = session.filterNotNull()
        .flatMapLatest { s -> s.state.map { if (it == SessionState.RUNNING) s else null } }
        .filterNotNull()
        .first()

    /** Stops the current session (tests, process shutdown). */
    suspend fun shutdown(reason: String = "shutdown") = mutex.withLock {
        current.value?.stop(reason)
        current.value = null
    }

    private class Start(val history: DemoHistoryConfig?, val until: Long?)

    private suspend fun switchTo(realm: Realm, reason: String, create: suspend (Int, RealmStorage) -> Pair<RuntimeSession, Start>): RuntimeSession =
        mutex.withLock {
            current.value?.stop(if (current.value?.realm == realm) "restart" else "realm_switch:$reason")
            current.value = null
            val storage = env.storage.open(realm)
            val (session, start) = create(nextId++, storage)
            current.value = session
            try {
                session.start(start.history, start.until)
            } catch (e: Exception) {
                env.logger.error("runtime", "session ${session.id} failed to start", e)
                session.stop("start_failed")
                current.value = null
                throw e
            }
            session
        }

    /** The virtual clock starts at local midnight [DemoHistoryConfig.days] days before [start] if a pre-roll will run. */
    private fun historyStart(start: Long, history: DemoHistoryConfig?): Long {
        if (history == null || history.days == 0 || env.historySimulator == null) return start
        val zone = env.zone()
        return Instant.ofEpochMilli(start).atZone(zone).toLocalDate().minusDays(history.days.toLong())
            .atStartOfDay(zone).toInstant().toEpochMilli()
    }
}
