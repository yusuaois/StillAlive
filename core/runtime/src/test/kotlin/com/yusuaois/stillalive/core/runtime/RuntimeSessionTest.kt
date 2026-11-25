package com.yusuaois.stillalive.core.runtime

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.StateSegment
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.runtime.history.DayPerturbation
import com.yusuaois.stillalive.core.runtime.history.DayTemplate
import com.yusuaois.stillalive.core.runtime.history.DemoHistoryConfig
import com.yusuaois.stillalive.core.runtime.history.HistoryReport
import com.yusuaois.stillalive.core.runtime.history.HistorySimulator
import com.yusuaois.stillalive.core.runtime.history.SimulatedReaction
import com.yusuaois.stillalive.core.runtime.timeline.PostureTimeline
import com.yusuaois.stillalive.core.runtime.timeline.postureTimeline
import com.yusuaois.stillalive.core.sensing.replay.ReplaySpeed
import com.yusuaois.stillalive.core.testing.TestAssets
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class RuntimeSessionTest {

    private fun at(time: String) = TestRuntime.at("2026-11-21T$time")
    private val everything = TimeRange.Absolute(0, Long.MAX_VALUE / 2)

    private suspend fun RuntimeSession.interaction(at: Long) = hub.appendEvent(
        Event(type = CoreIds.APP_INTERACTION, at = at, source = PluginId.CORE, payload = buildJsonObject { put("kind", "OPENED") }),
    )

    @Test
    fun `LIVE data are untouched by a replay and every replay run starts from empty data`() = runTest {
        val rt = TestRuntime(this, liveStart = at("08:00"))
        val live = rt.startLive()
        live.recorder.record(at("08:00"), ActivityClass.SITTING, Posture.SEDENTARY, 0.9f)
        rt.advanceTo(at("08:30"))
        val liveInteraction = live.interaction(at("08:30"))

        val replay1 = rt.startSynthetic(at("09:00"))
        assertThat(live.state.value).isEqualTo(SessionState.STOPPED)
        assertThat(replay1.realm).isEqualTo(Realm.REPLAY)
        assertThat(replay1.hub.events(EventFilter("core.app.interaction"), everything, 100)).isEmpty()
        assertThat(replay1.hub.segments(CoreIds.POSTURE, everything)).isEmpty()
        replay1.recorder.record(at("09:00"), ActivityClass.WALKING, Posture.ACTIVE, 0.9f)
        rt.advanceTo(at("09:10"))
        replay1.interaction(at("09:10"))

        val live2 = rt.startLive()
        assertThat(replay1.state.value).isEqualTo(SessionState.STOPPED)
        assertThat(live2.hub.events(EventFilter("core.app.interaction"), everything, 100)).containsExactly(liveInteraction)
        assertThat(live2.hub.segments(CoreIds.POSTURE, everything)).containsExactly(StateSegment(CoreIds.POSTURE, "SEDENTARY", at("08:00"), at("08:30"), 0.9f))
        val stops = live2.hub.events(EventFilter("core.session.stopped"), everything, 100)
        assertThat(stops.single().payload.getValue("reason").jsonPrimitive.content).isEqualTo("realm_switch:start_replay")

        val replay2 = rt.startSynthetic(at("09:00"))
        assertThat(replay2.hub.events(EventFilter("core.app.interaction"), everything, 100)).isEmpty()
        assertThat(replay2.hub.segments(CoreIds.POSTURE, everything)).isEmpty()
        assertThat(replay2.hub.events(EventFilter("core.session.started"), everything, 100)).hasSize(1)
        assertThat((rt.storage as InMemoryRealmStoresFactory).replayRuns).isEqualTo(2)
    }

    @Test
    fun `the pre-roll step hands the session to a history simulator, a no-op simulator passes through`() = runTest {
        val calls = mutableListOf<Pair<Int, Long>>()
        var stateDuringPreRoll: SessionState? = null
        val noop = object : HistorySimulator {
            override suspend fun preRoll(session: RuntimeSession, config: DemoHistoryConfig, until: Long): HistoryReport {
                calls += config.days to until
                stateDuringPreRoll = session.state.value
                return HistoryReport(config.days, session.clock.now(), until, remindersShown = 0, reactions = emptyMap())
            }
        }
        val rt = TestRuntime(this, historySimulator = noop)
        val states = mutableListOf<SessionState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            rt.controller.session.filterNotNull().flatMapLatest { it.state }.collect { states += it }
        }
        val template = object : DayTemplate {
            override val id = "office_day"
            override fun plan(date: LocalDate, zone: ZoneId): PostureTimeline = error("not used by the no-op simulator")
        }
        val config = DemoHistoryConfig(days = 3, seed = 42, template = template, perturbation = DayPerturbation.NONE, reactions = { _, _ -> SimulatedReaction.Ignore })

        val session = rt.startSynthetic(at("08:30"), config)

        assertThat(calls).containsExactly(3 to at("08:30"))
        assertThat(stateDuringPreRoll).isEqualTo(SessionState.PRE_ROLL)
        assertThat(states).containsAtLeast(SessionState.STARTING, SessionState.PRE_ROLL, SessionState.RUNNING).inOrder()
        assertThat(session.clock.now()).isEqualTo(at("08:30"))
        assertThat(session.history!!.days).isEqualTo(3)
        assertThat(session.presenter.target).isSameInstanceAs(rt.presenter)
        val generated = rt.events("core.demo.history_generated").single().payload
        assertThat(generated.getValue("from").jsonPrimitive.content.toLong()).isEqualTo(TestRuntime.at("2026-11-18T00:00"))
        assertThat(generated.getValue("to").jsonPrimitive.content.toLong()).isEqualTo(at("08:30"))
        assertThat(generated.getValue("template").jsonPrimitive.content).isEqualTo("office_day")
        val started = rt.events("core.session.started").single().payload
        assertThat(started.getValue("demoHistoryDays").jsonPrimitive.content).isEqualTo("3")
    }

    @Test
    fun `without a simulator the pre-roll is skipped`() = runTest {
        val rt = TestRuntime(this)
        val session = rt.startSynthetic(at("08:30"))
        assertThat(session.history).isNull()
        assertThat(session.clock.now()).isEqualTo(at("08:30"))
        assertThat(rt.events("core.demo.history_generated")).isEmpty()
    }

    @Test
    fun `after process death open LIVE segments are closed at the last heartbeat`() = runTest {
        val storage = InMemoryRealmStoresFactory()
        val first = TestRuntime(this, liveStart = at("09:00"), storage = storage)
        first.startLive()
        first.session.recorder.record(at("09:00"), ActivityClass.SITTING, Posture.SEDENTARY, 0.9f)
        first.advanceTo(at("09:10:30"))
        val second = TestRuntime(this, liveStart = at("12:00"), storage = storage)
        val session = second.startLive()
        assertThat(session.hub.segments(CoreIds.POSTURE, TimeRange.Today))
            .containsExactly(StateSegment(CoreIds.POSTURE, "SEDENTARY", at("09:00"), at("09:10"), 0.9f))
        assertThat(session.hub.segments(CoreIds.SENSING_STATUS, TimeRange.Today).single().end).isEqualTo(at("09:10"))
        assertThat(session.hub.state(CoreIds.POSTURE).value.value).isNull()
    }

    @Test
    fun `the posture-timeline DSL feeds a session through the recorder`() = runTest {
        val start = at("09:00")
        val timeline = postureTimeline(start) {
            walk(5.minutes)
            sit(50.minutes)
            stand(30.seconds)
            sit(20.minutes)
            repeat(2) {
                walk(1.minutes)
                lie(2.minutes)
            }
        }
        assertThat(timeline.end - timeline.start).isEqualTo((81.minutes + 30.seconds).inWholeMilliseconds)
        assertThat(timeline.timeIn(Posture.SEDENTARY)).isEqualTo(74.minutes.inWholeMilliseconds)
        assertThat(timeline.spanAt(at("09:55:10"))!!.activity).isEqualTo(ActivityClass.STANDING)

        val rt = TestRuntime(this)
        rt.startSynthetic(start)
        rt.play(timeline)
        val segments = rt.session.hub.segments(CoreIds.POSTURE, TimeRange.Today)
        assertThat(segments.map { it.value }).containsExactly(
            "ACTIVE", "SEDENTARY", "STANDING", "SEDENTARY", "ACTIVE", "SEDENTARY", "ACTIVE", "SEDENTARY",
        ).inOrder()
        assertThat(segments[2].start to segments[2].end).isEqualTo(at("09:55") to at("09:55:30"))
        assertThat(segments.last().end).isNull()
        val changes = rt.events("core.activity.posture_changed")
        assertThat(changes).hasSize(8)
        assertThat(changes[2].payload.getValue("previousDurationMs").jsonPrimitive.content).isEqualTo(50.minutes.inWholeMilliseconds.toString())
        assertThat(rt.session.hub.posture().value.posture).isEqualTo(Posture.SEDENTARY)
        // 09:00 + 5 + 50 + 0.5 + 20 + 1 + 2 + 1 min: the last lying span began at 10:19:30
        assertThat(rt.session.hub.posture().value.since).isEqualTo(at("10:19:30"))
    }

    @Test
    fun `a scenario replay session runs the real pipeline into the hub`() = runTest {
        val rt = TestRuntime(this, replayCatalog = TestAssets.replayCatalog)
        val session = rt.controller.startReplay(
            ReplayRequest(ReplaySource.ScenarioReplay("short_mix", LocalDate.of(2026, 11, 21), ReplaySpeed.UNPACED)),
        )
        val replay = requireNotNull(session.replay)
        replay.driver.state.first { it.finished }
        runCurrent()
        val postures = session.hub.segments(CoreIds.POSTURE, TimeRange.Today).map { it.value }.toSet()
        assertThat(postures).containsAtLeast("ACTIVE", "SEDENTARY", "STANDING")
        assertThat(session.hub.segments(CoreIds.ACTIVITY_CLASS, TimeRange.Today).map { it.value }.toSet()).containsAtLeast("WALKING", "SITTING", "LYING")
        assertThat(session.hub.state(CoreIds.SENSING_STATUS).value.value).isNull()
        assertThat(session.clock.now()).isEqualTo(replay.driver.endEpochMs)
        val started = rt.events("core.session.started").single().payload
        assertThat(started.getValue("scenario").jsonPrimitive.content).isEqualTo("short_mix")
        assertThat(started.getValue("realm").jsonPrimitive.content).isEqualTo("REPLAY")
    }
}
