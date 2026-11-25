package com.yusuaois.stillalive.feature.hydration

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.data.DndWindow
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Test

/**
 * Adaptive timing on the virtual clock in Smart mode: the first reminder of the day is due at 09:00 (awake window
 * 07:00–23:00, no do-not-disturb unless a test sets one).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AdaptiveTimingScenarioTest {

    private fun at(time: String) = TestRuntime.at("2026-11-21T$time")

    private suspend fun TestScope.runtime(seed: Long = 2026L, adaptive: Boolean = true, dnd: List<DndWindow> = emptyList()): TestRuntime {
        val rt = TestRuntime(this, plugins = listOf(HydrationPluginFactory), randomSeed = seed)
        rt.settings.set(HydrationManifest.ID, HydrationSettings.MODE, JsonPrimitive(ReminderMode.SMART.name))
        rt.settings.set(HydrationManifest.ID, HydrationSettings.ADAPTIVE_TIMING, JsonPrimitive(adaptive))
        rt.settings.set(PluginId.CORE, "dnd_windows", JsonPrimitive(DndWindow.encode(dnd)))
        rt.startSynthetic(at("07:00"))
        sit(rt, at("07:00"))
        return rt
    }

    private suspend fun sit(rt: TestRuntime, t: Long) = rt.session.recorder.record(t, ActivityClass.SITTING, Posture.SEDENTARY, 0.9f)
    private suspend fun stand(rt: TestRuntime, t: Long) = rt.session.recorder.record(t, ActivityClass.STANDING, Posture.STANDING, 0.9f)

    /** Adds past rounds that make waiting clearly the best way when sitting with the screen off. */
    private suspend fun waitingWorks(rt: TestRuntime) {
        val key = AdaptiveTiming.Situation(AdaptiveTiming.Activity.SITTING, AdaptiveTiming.Screen.OFF).key
        val day = 86_400_000L
        repeat(40) { i ->
            for ((arm, answered) in listOf("NOW" to (i < 4), "WAIT" to (i < 36))) {
                rt.session.hub.appendEvent(
                    Event(
                        type = HydrationIds.TIMING_OUTCOME, at = at("08:00") - (i % 20 + 1) * day, source = HydrationManifest.ID,
                        payload = buildJsonObject {
                            put("roundStart", 0L)
                            put("situation", key)
                            put("arm", arm)
                            put("moment", "now")
                            put("waitedMs", 0L)
                            put("answered", if (answered) 1 else 0)
                        },
                    ),
                )
            }
        }
    }

    private suspend fun TestRuntime.decisions() = events("hydration.timing_decision").map { it.payload }
    private suspend fun TestRuntime.outcomes() = events("hydration.timing_outcome").map { it.payload }
    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    private suspend fun TestRuntime.reason() = session.hub.state(HydrationIds.REMINDER_REASON).value.value

    @Test
    fun `waiting - getting up releases the reminder at once and the round teaches the policy`() = runTest {
        val rt = runtime()
        waitingWorks(rt)
        rt.advanceTo(at("09:00") + 1_000)
        val decision = rt.decisions().single()
        assertThat(decision.str("situation")).isEqualTo("SITTING_OFF")
        assertThat(decision.str("period")).isEqualTo("MORNING")
        assertThat(decision.str("arm")).isEqualTo("WAIT")
        assertThat(decision.getValue("deadline").jsonPrimitive.long).isEqualTo(at("09:00") + 20 * 60_000L)
        assertThat(rt.reason()).isEqualTo("WAIT_MOMENT_20")
        assertThat(rt.session.hub.query(MetricQuery(HydrationIds.NEXT_REMINDER, TimeRange.Today, agg = Aggregation.LAST)).value)
            .isEqualTo(at("09:20").toDouble())
        rt.advanceTo(at("09:07"))
        assertThat(rt.presenter.shown).isEmpty()

        stand(rt, at("09:07"))
        rt.advanceTo(at("09:07") + 1_000)
        assertThat(rt.presenter.shown).hasSize(1)
        val shown = rt.events("core.reminder.shown").single().payload.getValue("context").jsonObject.getValue("extras").jsonObject
        assertThat(shown.str("timingArm")).isEqualTo("WAIT")
        assertThat(shown.str("timingMoment")).isEqualTo("got_up")
        assertThat(shown.getValue("timingWaitedMs").jsonPrimitive.long).isIn(com.google.common.collect.Range.closed(7 * 60_000L, 7 * 60_000L + 1_000))
        assertThat(shown.keys).containsAtLeast("timingSituation", "timingSample_NOW", "timingSample_WAIT")

        rt.advanceTo(at("09:12"))
        rt.session.host.invokeAction(HydrationManifest.ID, PluginAction("intake", buildJsonObject { put("ml", 250) }, ActionOrigin.WIDGET))
        rt.advanceTo(at("09:13"))
        val outcome = rt.outcomes().single()
        assertThat(outcome.str("arm")).isEqualTo("WAIT")
        assertThat(outcome.str("moment")).isEqualTo("got_up")
        assertThat(outcome.str("answered")).isEqualTo("1")
        assertThat(outcome.getValue("roundStart").jsonPrimitive.long).isIn(com.google.common.collect.Range.closed(at("09:07"), at("09:07") + 1_000))
    }

    @Test
    fun `waiting never lasts longer than the maximum - without a good moment it comes at the deadline`() = runTest {
        val rt = runtime()
        waitingWorks(rt)
        rt.advanceTo(at("09:19"))
        assertThat(rt.presenter.shown).isEmpty()
        rt.advanceTo(at("09:20") + 1_000)
        assertThat(rt.presenter.shown).hasSize(1)
        rt.advanceTo(at("10:00"))
        val outcome = rt.outcomes().single()
        assertThat(outcome.str("moment")).isEqualTo("deadline")
        assertThat(outcome.getValue("waitedMs").jsonPrimitive.long).isEqualTo(20 * 60_000L)
        assertThat(outcome.str("answered")).isEqualTo("0")
    }

    @Test
    fun `a drink while waiting withdraws the reminder - no reminder, nothing learned`() = runTest {
        val rt = runtime()
        waitingWorks(rt)
        rt.advanceTo(at("09:05"))
        assertThat(rt.reason()).isEqualTo("WAIT_MOMENT_20")
        rt.session.host.invokeAction(HydrationManifest.ID, PluginAction("intake", buildJsonObject { put("ml", 250) }, ActionOrigin.WIDGET))
        rt.advanceTo(at("09:30"))
        assertThat(rt.presenter.shown).isEmpty()
        assertThat(rt.outcomes()).isEmpty()
        assertThat(rt.reason()).isNotEqualTo("WAIT_MOMENT_20")
    }

    @Test
    fun `the maximum wait setting sets the deadline`() = runTest {
        val rt = runtime()
        waitingWorks(rt)
        rt.settings.set(HydrationManifest.ID, HydrationSettings.MAX_WAIT, JsonPrimitive("10"))
        rt.advanceTo(at("09:00") + 1_000)
        val decision = rt.decisions().single()
        assertThat(decision.str("arm")).isEqualTo("WAIT")
        assertThat(decision.getValue("deadline").jsonPrimitive.long).isEqualTo(at("09:10"))
        assertThat(decision.getValue("maxWaitMs").jsonPrimitive.long).isEqualTo(10 * 60_000L)
        assertThat(rt.reason()).isEqualTo("WAIT_MOMENT_10")
        rt.advanceTo(at("09:30"))
        assertThat(rt.events("core.reminder.shown").first().at).isIn(com.google.common.collect.Range.closed(at("09:10"), at("09:10") + 1_000))
    }

    @Test
    fun `do not disturb - nothing is sent, and a held-back round is not learned from`() = runTest {
        val rt = runtime(dnd = listOf(DndWindow("Meeting", "08:30", "10:00")))
        rt.advanceTo(at("09:59"))
        assertThat(rt.decisions()).isNotEmpty()
        assertThat(rt.presenter.shown).isEmpty()
        rt.advanceTo(at("10:01"))
        assertThat(rt.presenter.shown).hasSize(1)
        rt.advanceTo(at("10:40"))
        assertThat(rt.events("hydration.round_ended")).hasSize(1)
        assertThat(rt.outcomes()).isEmpty()
    }

    @Test
    fun `the same seed gives the same decisions`() {
        val a = day(seed = 11)
        val b = day(seed = 11)
        val c = day(seed = 12)
        assertThat(a.decisions).isNotEmpty()
        assertThat(a.decisions).isEqualTo(b.decisions)
        assertThat(a.decisions).isNotEqualTo(c.decisions)
    }

    @Test
    fun `adaptive timing never sends more reminders than fixed timing`() {
        for (seed in 1L..4L) {
            val adaptive = day(seed)
            val fixed = day(seed, adaptive = false)
            assertThat(adaptive.decisions).isNotEmpty()
            assertThat(fixed.decisions).isEmpty()
            assertThat(adaptive.shown).isAtMost(fixed.shown)
        }
    }

    /**
     * Adds 59 policy rounds that waited and were rarely answered (11), while sending at once (rounds of an earlier
     * pause) was answered 27 of 30 times, so the 60th policy round trips the guard.
     */
    private suspend fun waitingStoppedWorking(rt: TestRuntime) {
        val key = AdaptiveTiming.Situation(AdaptiveTiming.Activity.SITTING, AdaptiveTiming.Screen.OFF).key
        val hour = 3_600_000L
        fun outcome(at: Long, arm: String, answered: Boolean, mode: String) = Event(
            type = HydrationIds.TIMING_OUTCOME, at = at, source = HydrationManifest.ID,
            payload = buildJsonObject {
                put("roundStart", at)
                put("situation", key)
                put("arm", arm)
                put("moment", "now")
                put("waitedMs", 0L)
                put("answered", if (answered) 1 else 0)
                put("mode", mode)
            },
        )
        repeat(30) { i -> rt.session.hub.appendEvent(outcome(at("07:00") - (10 + i % 15) * 24 * hour - i * 60_000L, "NOW", i < 27, "paused")) }
        repeat(59) { i -> rt.session.hub.appendEvent(outcome(at("07:00") - (i + 1) * 4 * hour, "WAIT", i < 11, "policy")) }
    }

    @Test
    fun `the guard sends at once for a week when the policy does clearly worse than now`() = runTest {
        val rt = runtime()
        waitingStoppedWorking(rt)
        rt.advanceTo(at("09:00") + 1_000)
        val first = rt.decisions().single()
        assertThat(first.str("mode")).isEqualTo("policy")
        assertThat(first.str("arm")).isEqualTo("NOW")
        rt.advanceTo(at("09:05"))
        rt.session.host.invokeAction(HydrationManifest.ID, PluginAction("intake", buildJsonObject { put("ml", 250) }, ActionOrigin.WIDGET))
        rt.advanceTo(at("09:06"))
        val guard = rt.events("hydration.timing_guard").single().payload
        assertThat(guard.str("rounds")).isEqualTo("60")
        assertThat(guard.str("answered").toDouble()).isWithin(1e-9).of(0.2)
        assertThat(guard.str("expectedNow").toDouble()).isGreaterThan(0.8)
        assertThat(guard.getValue("until").jsonPrimitive.long).isEqualTo(at("09:05") + 7 * 86_400_000L)
        rt.advanceTo(at("15:00"), step = kotlin.time.Duration.parse("10s"))
        val paused = rt.decisions().drop(1)
        assertThat(paused).isNotEmpty()
        paused.forEach { d ->
            assertThat(d.str("mode")).isEqualTo("paused")
            assertThat(d.str("arm")).isEqualTo("NOW")
            assertThat(d.keys).doesNotContain("sampleNow")
        }
        val modes = rt.events("core.reminder.shown").mapNotNull { e ->
            e.payload.getValue("context").jsonObject.getValue("extras").jsonObject["timingMode"]?.jsonPrimitive?.content
        }
        assertThat(modes.first()).isEqualTo("policy")
        assertThat(modes.drop(1)).contains("paused")
    }

    private class Day(val decisions: List<String>, val shown: Int)

    /** Plays a day of office work (sitting, a short walk every 50 min) without answering any reminder. */
    private fun day(seed: Long, adaptive: Boolean = true): Day {
        var result = Day(emptyList(), 0)
        runTest {
            val rt = runtime(seed, adaptive)
            var t = at("07:00")
            while (t < at("19:00")) {
                sit(rt, t)
                rt.advanceTo(t + 45 * 60_000L, step = kotlin.time.Duration.parse("10s"))
                stand(rt, t + 45 * 60_000L)
                rt.advanceTo(t + 50 * 60_000L, step = kotlin.time.Duration.parse("10s"))
                t += 50 * 60_000L
            }
            result = Day(rt.decisions().map { "${it.str("arm")}:${it.str("sampleNow")}" }, rt.events("core.reminder.shown").count { e ->
                e.payload.getValue("context").jsonObject.getValue("extras").jsonObject["followUp"] == null
            })
        }
        return result
    }
}
