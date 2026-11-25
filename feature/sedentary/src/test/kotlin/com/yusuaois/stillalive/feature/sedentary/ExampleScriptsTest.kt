package com.yusuaois.stillalive.feature.sedentary

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.pluginhost.PluginState
import com.yusuaois.stillalive.core.runtime.scriptPluginId
import com.yusuaois.stillalive.core.runtime.timeline.postureTimeline
import com.yusuaois.stillalive.core.scripting.ScriptCheck
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import kotlin.time.Duration.Companion.minutes

/** The example scripts shipped in assets/scripts run on the real runtime and publish what their docs promise. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExampleScriptsTest {

    private fun at(time: String, day: Int = 21) = TestRuntime.at("2026-11-${day}T$time")

    private val assets = File(requireNotNull(System.getProperty("stillalive.assetsDir")), "scripts")

    private suspend fun TestScope.runtime(start: String = "08:00"): TestRuntime =
        TestRuntime(this, plugins = listOf(SedentaryPluginFactory)).also { it.startSynthetic(at(start)) }

    private suspend fun TestRuntime.install(name: String) {
        val source = File(assets, "$name.js").readText()
        val check = scriptService.check(source)
        assertThat(check).isInstanceOf(ScriptCheck.Valid::class.java)
        val manifest = (check as ScriptCheck.Valid).manifest
        assertThat(manifest.id).isEqualTo(name)
        scriptService.save(manifest, source, manifest.capabilities)
        scope.runCurrent()
        assertThat(session.host.status(scriptPluginId(name))?.state).isEqualTo(PluginState.RUNNING)
    }

    private suspend fun TestRuntime.metric(id: String, range: TimeRange = TimeRange.Today, agg: Aggregation? = null) =
        session.hub.query(MetricQuery(MetricId(id), range, agg = agg)).value

    private fun TestRuntime.widgets(script: String) = dashboard.entries.value.filter { it.owner == scriptPluginId(script) }.map { it.spec.id }

    private val morning = postureTimeline(at("08:00")) {
        walk(10.minutes)
        sit(40.minutes)
        walk(10.minutes)
        sit(20.minutes)
        stand(5.minutes)
    }

    @Test
    fun `focus_breaks publishes its score, adds its card and reminds once per long bout`() = runTest {
        val rt = runtime()
        rt.install("focus_breaks")
        rt.play(morning)

        assertThat(rt.widgets("focus_breaks")).containsExactly("score")
        val reminders = rt.presenter.shown.filter { it.title.english == "Focus block done" }
        assertThat(reminders).hasSize(1)
        assertThat(reminders.single().body.english).startsWith("You have been sitting for 30 min")

        assertThat(rt.metric("user.focus_breaks.score", agg = Aggregation.LAST)).isEqualTo(50.0)
        rt.advanceTo(at("09:30"))
        assertThat(rt.metric("sedentary.breaks_count")).isEqualTo(2.0)
        assertThat(rt.metric("user.focus_breaks.score", agg = Aggregation.LAST)).isEqualTo(100.0)
        assertThat(rt.scriptLogs.entries("focus_breaks").map { it.message }).contains("reminded after 30 min")
    }

    @Test
    fun `walking_minutes reports the active time of the last hour and a per-hour chart`() = runTest {
        val rt = runtime()
        rt.install("walking_minutes")
        rt.play(morning)
        rt.advanceTo(at("09:30"))

        assertThat(rt.metric("user.walking_minutes.last_hour", agg = Aggregation.LAST)).isEqualTo(10.minutes.inWholeMilliseconds.toDouble())
        assertThat(rt.widgets("walking_minutes")).containsExactly("last-hour", "per-hour")
    }

    @Test
    fun `weekly_trend needs two days of data, then publishes the slope`() = runTest {
        val rt = runtime()
        rt.install("weekly_trend")
        rt.play(postureTimeline(at("08:00")) { sit(60.minutes); walk(10.minutes) })
        rt.advanceTo(at("10:00"))
        assertThat(rt.widgets("weekly_trend")).isEmpty()
        assertThat(rt.scriptLogs.entries("weekly_trend").first().message).isEqualTo("days with data: 1 slope ms/day: null")

        rt.advanceTo(at("08:00", day = 22), step = 1.minutes)
        rt.play(postureTimeline(at("08:00", day = 22)) { sit(120.minutes); walk(10.minutes) })
        rt.advanceTo(at("11:00", day = 22))
        assertThat(rt.metric("user.weekly_trend.trend", TimeRange.Days(7), Aggregation.LAST)).isEqualTo(60.minutes.inWholeMilliseconds.toDouble())
        assertThat(rt.widgets("weekly_trend")).containsExactly("trend", "week")
    }
}
