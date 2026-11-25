package com.yusuaois.stillalive.feature.sedentary

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.runtime.timeline.postureTimeline
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SedentaryScenarioTest {

    private fun at(time: String) = TestRuntime.at("2026-11-21T$time")

    private suspend fun TestScope.runtime(start: String, settings: Map<String, JsonPrimitive> = emptyMap()): TestRuntime {
        val rt = TestRuntime(this, plugins = listOf(SedentaryPluginFactory))
        settings.forEach { (key, value) -> rt.settings.set(SedentaryManifest.ID, key, value) }
        rt.startSynthetic(at(start))
        return rt
    }

    private suspend fun TestRuntime.fired() = events("core.reminder.fired").filter { it.payload.getValue("pluginId").jsonPrimitive.content == "sedentary" }.map { it.at }

    private suspend fun TestRuntime.value(metric: MetricId, range: TimeRange = TimeRange.Today, agg: Aggregation? = null) =
        session.hub.query(MetricQuery(metric, range, agg = agg)).value

    @Test
    fun `first reminder at bout start + 45 min, repeat after 15 min, a break auto-resolves and counts as complied`() = runTest {
        val rt = runtime("09:00")
        rt.play(
            postureTimeline(at("09:00")) {
                walk(5.minutes)
                sit(62.minutes)
                walk(10.minutes)
            },
        )
        assertThat(rt.fired()).containsExactly(at("09:50"), at("10:05")).inOrder()
        assertThat(rt.presenter.shown.map { it.title.english }).containsExactly("Time to stand up", "Time to stand up")
        assertThat(rt.presenter.shown.last().body.english).contains("60 min")

        val resolved = rt.events("core.reminder.auto_resolved").single()
        assertThat(resolved.at).isEqualTo(at("10:08"))
        assertThat(resolved.payload.getValue("latencyMs").jsonPrimitive.long).isEqualTo(3.minutes.inWholeMilliseconds)
        assertThat(rt.presenter.visible).isEmpty()

        val complied = rt.events("sedentary.reminder_complied").single().payload
        assertThat(complied.getValue("latencyMs").jsonPrimitive.long).isEqualTo(2.minutes.inWholeMilliseconds)
        assertThat(complied.getValue("reminderId").jsonPrimitive.content).isEqualTo(resolved.payload.getValue("reminderId").jsonPrimitive.content)

        val bout = rt.session.hub.segments(SedentaryIds.BOUT, TimeRange.Today).single()
        assertThat(bout.start to bout.end).isEqualTo(at("09:05") to at("10:07"))
        val breakEvent = rt.events("sedentary.break").single().payload
        assertThat(breakEvent.getValue("boutDurationMs").jsonPrimitive.long).isEqualTo(62.minutes.inWholeMilliseconds)
        assertThat(rt.events("core.reminder.cancelled").single().payload.getValue("reason").jsonPrimitive.content).isEqualTo("break_detected")
    }

    @Test
    fun `snooze moves the next reminder, then the repeat interval applies again`() = runTest {
        val rt = runtime("09:00", mapOf(SedentarySettings.SNOOZE to JsonPrimitive(10.minutes.inWholeMilliseconds)))
        rt.play(postureTimeline(at("09:00")) { sit(46.minutes) })
        val first = rt.presenter.shown.single()
        assertThat(first.actions.map { it.label.english }).containsExactly("Snooze 10 min", "OK").inOrder()
        rt.session.engine.onUserAction(first.reminderIds.single(), "snooze")
        rt.play(postureTimeline(at("09:46")) { sit(45.minutes) })
        assertThat(rt.fired()).containsExactly(at("09:45"), at("09:56"), at("10:11"), at("10:26")).inOrder()
        assertThat(rt.events("core.reminder.action").single().payload.getValue("actionId").jsonPrimitive.content).isEqualTo("snooze")
    }

    @Test
    fun `reminders only inside the work hours`() = runTest {
        val rt = runtime("08:00", mapOf(SedentarySettings.WORK_START to JsonPrimitive("09:00"), SedentarySettings.WORK_END to JsonPrimitive("20:00")))
        rt.play(postureTimeline(at("08:00")) { sit(70.minutes); walk(10.minutes) })
        assertThat(rt.fired()).containsExactly(at("09:00"))
        rt.play(postureTimeline(at("19:30")) { sit(80.minutes) })
        assertThat(rt.fired()).containsExactly(at("09:00"))
        assertThat(rt.session.engine.active.value.filter { it.plugin == SedentaryManifest.ID }).isEmpty()
    }

    @Test
    fun `a 30 s stand and a short unknown posture do not end the bout`() = runTest {
        val rt = runtime("09:00")
        rt.play(
            postureTimeline(at("09:00")) {
                sit(20.minutes)
                stand(30.seconds)
                sit(10.minutes)
                unknown(90.seconds)
                sit(20.minutes)
                walk(5.minutes)
            },
        )
        assertThat(rt.fired()).containsExactly(at("09:45"))
        val bouts = rt.session.hub.segments(SedentaryIds.BOUT, TimeRange.Today)
        assertThat(bouts.map { it.start to it.end }).containsExactly(at("09:00") to at("09:52"))
        assertThat(rt.events("sedentary.break")).hasSize(1)
        assertThat(rt.events("sedentary.reminder_complied")).isEmpty()
    }

    @Test
    fun `a long unknown posture ends the bout without a break`() = runTest {
        val rt = runtime("09:00")
        rt.play(postureTimeline(at("09:00")) { sit(20.minutes); unknown(5.minutes); sit(5.minutes) })
        val bouts = rt.session.hub.segments(SedentaryIds.BOUT, TimeRange.Today)
        assertThat(bouts.first().start to bouts.first().end).isEqualTo(at("09:00") to at("09:20"))
        assertThat(rt.events("sedentary.break")).isEmpty()
    }

    @Test
    fun `every sedentary metric matches the hand-computed values`() = runTest {
        val rt = runtime("09:00")
        rt.play(
            postureTimeline(at("09:00")) {
                walk(10.minutes)
                sit(40.minutes)
                stand(5.minutes)
                sit(31.minutes)
                walk(4.minutes)
                sit(20.minutes)
            },
        )
        val min = 60_000.0
        assertThat(rt.value(SedentaryIds.SITTING_TIME)).isEqualTo(91 * min)
        assertThat(rt.value(SedentaryIds.STANDING_TIME)).isEqualTo(5 * min)
        assertThat(rt.value(SedentaryIds.ACTIVE_TIME)).isEqualTo(14 * min)
        assertThat(rt.value(SedentaryIds.CURRENT_BOUT)).isEqualTo(20 * min)
        assertThat(rt.value(SedentaryIds.LONGEST_BOUT)).isEqualTo(40 * min)
        assertThat(rt.value(SedentaryIds.LONGEST_BOUT, agg = Aggregation.COUNT)).isEqualTo(3.0)
        assertThat(rt.value(SedentaryIds.LONG_BOUTS)).isEqualTo(2.0)
        assertThat(rt.value(SedentaryIds.BREAKS)).isEqualTo(2.0)
        assertThat(rt.value(SedentaryIds.RATIO)!!).isWithin(1e-9).of(91.0 / 110.0)
        assertThat(rt.value(SedentaryIds.COMPLIANCE)).isNull()
        assertThat(rt.value(SedentaryIds.THRESHOLD)).isEqualTo(45 * min)
        assertThat(rt.fired()).isEmpty()
    }
}
