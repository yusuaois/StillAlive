package com.yusuaois.stillalive

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.DndWindow
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.runtime.CoreDefaults
import com.yusuaois.stillalive.core.runtime.CoreSettings
import com.yusuaois.stillalive.core.runtime.history.SyntheticHistorySimulator
import com.yusuaois.stillalive.core.runtime.timeline.PostureTimeline
import com.yusuaois.stillalive.core.runtime.timeline.TimelineSpan
import com.yusuaois.stillalive.core.runtime.timeline.postureTimeline
import com.yusuaois.stillalive.core.testing.TestRuntime
import com.yusuaois.stillalive.demo.DemoHistory
import com.yusuaois.stillalive.demo.OfficeDayTemplate
import com.yusuaois.stillalive.feature.activity.ActivityPluginFactory
import com.yusuaois.stillalive.feature.hydration.HydrationPluginFactory
import com.yusuaois.stillalive.feature.safety.SafetyManifest
import com.yusuaois.stillalive.feature.safety.SafetyPluginFactory
import com.yusuaois.stillalive.feature.safety.SafetySettings
import com.yusuaois.stillalive.feature.sedentary.SedentaryPluginFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * The safety check on 28 days of demo history (false checks) and an incident day (silent from 14:00) for minimum
 * thresholds of 1.5, 2 and 3 h, and 2 h with a Tuesday 15:00–16:00 do-not-disturb window, which only defers the
 * question. Writes `build/reports/safety/safety_check.md`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SafetyEvaluationTest {

    private val zone = ZoneId.of("Europe/Berlin")
    private val incidentDate = LocalDate.of(2026, 11, 24) // a Tuesday
    private val start = TestRuntime.at("2026-11-24T07:00")
    private val days = 28
    private val meeting = DndWindow("Meeting", "15:00", "16:00", listOf("TUE"))

    /** A check in the history: when it started, since when it was silent, how far it went and how it ended. */
    data class Check(val at: Long, val since: Long, val step: Int, val end: String)

    data class Result(
        val label: String, val checks: List<Check>, val alarms: Int, val contacts: Int, val signals: Int,
        val lastSign: Long?, val step1At: Long?, val toStep1: Long?, val toStep2: Long?, val toStep3: Long?,
    )

    private suspend fun TestScope.evaluate(threshold: Duration, extraDnd: List<DndWindow> = emptyList()): Result {
        val rt = TestRuntime(
            this, plugins = listOf(SedentaryPluginFactory, HydrationPluginFactory, ActivityPluginFactory, SafetyPluginFactory),
            historySimulator = SyntheticHistorySimulator(),
        )
        rt.settings.set(SafetyManifest.ID, SafetySettings.ENABLED, JsonPrimitive(true))
        rt.settings.set(SafetyManifest.ID, SafetySettings.MIN_THRESHOLD, JsonPrimitive(threshold.inWholeMilliseconds))
        if (extraDnd.isNotEmpty()) {
            rt.settings.set(PluginId.CORE, CoreSettings.DND_WINDOWS, JsonPrimitive(DndWindow.encode(CoreDefaults.DND_WINDOWS + extraDnd)))
        }
        rt.startSynthetic(start, DemoHistory.config(days))
        val history = TimeRange.Absolute(start - days * DAY, start)
        val ends = rt.session.hub.events(EventFilter("safety.check_ended"), history, 10_000).sortedBy { it.at }
        val checks = rt.session.hub.events(EventFilter("safety.check_started"), history, 10_000).sortedBy { it.at }.map { c ->
            val end = ends.firstOrNull { it.at >= c.at }
            Check(
                c.at, c.payload.getValue("since").jsonPrimitive.content.toLong(),
                end?.payload?.get("step")?.jsonPrimitive?.content?.toInt() ?: 1,
                end?.payload?.get("reason")?.jsonPrimitive?.content ?: "open",
            )
        }
        val escalations = rt.session.hub.events(EventFilter("safety.escalated"), history, 10_000)
        val signals = rt.session.hub.events(EventFilter("core.liveness.signal"), history, 100_000).size

        val plan = OfficeDayTemplate.plan(incidentDate, zone)
        val cut = TestRuntime.at("2026-11-24T13:58")
        val before = plan.spans.filter { it.start < cut }.map { TimelineSpan(it.start, minOf(it.end, cut), it.activity) }
        val tail = postureTimeline(cut) {
            walk(2.minutes)
            lie(6.hours)
        }
        rt.play(PostureTimeline(before + tail.spans), step = 30.kotlinSeconds)
        val day = TimeRange.Absolute(TestRuntime.at("2026-11-24T14:00"), TestRuntime.at("2026-11-24T21:00"))
        val firstCheck = rt.session.hub.events(EventFilter("safety.check_started"), day, 10).minByOrNull { it.at }
        val steps = rt.session.hub.events(EventFilter("safety.escalated"), day, 10).sortedBy { it.at }
        val lastSign = firstCheck?.payload?.get("lastSign")?.jsonPrimitive?.content?.toLong()
        fun since(at: Long?) = if (at == null || lastSign == null) null else at - lastSign
        val label = "${threshold.inWholeMinutes} min" + if (extraDnd.isEmpty()) "" else " + Meeting Tue 15–16"
        return Result(
            label, checks, escalations.count { it.payload.getValue("step").jsonPrimitive.content == "2" },
            escalations.count { it.payload.getValue("step").jsonPrimitive.content == "3" }, signals,
            lastSign, firstCheck?.at, since(firstCheck?.at),
            since(steps.firstOrNull { it.payload.getValue("step").jsonPrimitive.content == "2" }?.at),
            since(steps.firstOrNull { it.payload.getValue("step").jsonPrimitive.content == "3" }?.at),
        )
    }

    @Test
    fun `false checks and detection times for 1_5, 2 and 3 h`() = runTest(timeout = Duration.parse("15m")) {
        val results = listOf(evaluate(90.minutes), evaluate(2.hours), evaluate(3.hours), evaluate(2.hours, listOf(meeting)))
        val report = report(results)
        File("build/reports/safety").mkdirs()
        File("build/reports/safety/safety_check.md").writeText(report)
        println(report)
        val default = results[1]
        assertThat(default.signals).isGreaterThan(days * 20)
        assertThat(default.toStep1).isNotNull()
        assertThat(default.toStep1!!).isAtLeast(2.hours.inWholeMilliseconds)
        assertThat(default.toStep3!! - default.toStep1!!).isEqualTo(20.minutes.inWholeMilliseconds)
        assertThat(results[0].checks.size).isAtLeast(default.checks.size)
        assertThat(results[2].checks.size).isAtMost(default.checks.size)
        val withMeeting = results[3]
        assertThat(withMeeting.step1At).isEqualTo(TestRuntime.at("2026-11-24T16:00"))
        assertThat(withMeeting.toStep3!! - withMeeting.toStep1!!).isEqualTo(20.minutes.inWholeMilliseconds)
    }

    private fun report(results: List<Result>): String = buildString {
        fun min(ms: Long?) = ms?.let { "%d min".format(it / 60_000) } ?: "—"
        fun time(at: Long) = DateTimeFormatter.ofPattern("HH:mm").withZone(zone).format(Instant.ofEpochMilli(at))
        val dayTime = DateTimeFormatter.ofPattern("EEE dd.MM. HH:mm", Locale.ENGLISH).withZone(zone)
        val weeks = days / 7.0
        appendLine(
            "| Minimum threshold | Checks in $days days (false) | per week | Alarms (step 2) | Contacts (step 3) | " +
                "Incident: last sign | step 1 at | → step 1 | → step 2 | → step 3 |",
        )
        appendLine("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |")
        for (r in results) {
            appendLine(
                "| ${r.label} | ${r.checks.size} | ${"%.1f".format(r.checks.size / weeks)} | ${r.alarms} | ${r.contacts} | " +
                    "${r.lastSign?.let(::time) ?: "—"} | ${r.step1At?.let(::time) ?: "—"} | ${min(r.toStep1)} | ${min(r.toStep2)} | ${min(r.toStep3)} |",
            )
        }
        appendLine()
        appendLine("Signs of life in the history: ${results[1].signals} events (at most one per 5 min).")
        appendLine()
        appendLine("False checks in the history (start, silent since, furthest step, how it ended):")
        appendLine()
        for (r in results) {
            val list = r.checks.joinToString("; ") {
                "${dayTime.format(Instant.ofEpochMilli(it.at))} (since ${time(it.since)}, step ${it.step}, ${it.end})"
            }
            appendLine("- **${r.label}:** ${list.ifEmpty { "none" }}")
        }
    }

    private companion object {
        const val DAY = 86_400_000L
        val Int.kotlinSeconds: Duration get() = Duration.parse("${this}s")
    }
}
