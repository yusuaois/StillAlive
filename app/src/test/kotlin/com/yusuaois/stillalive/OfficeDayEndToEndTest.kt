package com.yusuaois.stillalive

import com.yusuaois.stillalive.feature.hydration.HydrationSettings
import com.yusuaois.stillalive.feature.hydration.HydrationManifest
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.runtime.CoreDefaults
import com.yusuaois.stillalive.core.runtime.ReplayRequest
import com.yusuaois.stillalive.core.runtime.ReplaySource
import com.yusuaois.stillalive.core.sensing.replay.ReplaySpeed
import com.yusuaois.stillalive.core.testing.TestAssets
import com.yusuaois.stillalive.core.testing.TestRuntime
import com.yusuaois.stillalive.feature.hydration.HydrationDefaults
import com.yusuaois.stillalive.feature.hydration.HydrationPluginFactory
import com.yusuaois.stillalive.feature.sedentary.SedentaryDefaults
import com.yusuaois.stillalive.feature.sedentary.SedentaryPluginFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The whole *Office day* scenario (08:30 – 18:30) headless: replay data through the real pipeline, plugins and
 * ReminderEngine on virtual time, nobody reacting. Times carry a tolerance for recognition latency.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfficeDayEndToEndTest {

    private val zone = TestRuntime.BERLIN
    private val date = LocalDate.of(2026, 11, 21)
    private fun t(hhmm: String): Long = TestRuntime.at("${date}T$hhmm", zone)
    private fun hhmm(at: Long) = DateTimeFormatter.ofPattern("HH:mm:ss").format(Instant.ofEpochMilli(at).atZone(zone))
    private fun pluginOf(e: Event) = (e.payload["pluginId"] as JsonPrimitive).content

    private val longBouts = listOf(
        "08:47" to "09:50", "10:00" to "10:55",
        "10:57" to "12:00",
        "12:50" to "14:15", "14:20" to "15:08", "15:13" to "16:30", "16:35" to "17:30",
    )

    @Test
    fun `office day end to end`() = runTest(timeout = 10.minutes) {
        val rt = TestRuntime(this, plugins = listOf(SedentaryPluginFactory, HydrationPluginFactory), replayCatalog = TestAssets.replayCatalog)
        rt.settings.set(HydrationManifest.ID, HydrationSettings.ADAPTIVE_TIMING, JsonPrimitive(false))
        val session = rt.controller.startReplay(ReplayRequest(ReplaySource.ScenarioReplay("office_day", date, ReplaySpeed.UNPACED)))
        requireNotNull(session.replay).driver.state.first { it.finished }
        runCurrent()
        suspend fun metric(id: String) = requireNotNull(session.hub.query(MetricQuery(MetricId(id), TimeRange.Today)).value) { id }

        val fired = rt.events("core.reminder.fired")
        val sedentary = fired.filter { pluginOf(it) == "sedentary" }
        val drinks = fired.filter { pluginOf(it) == "hydration" }
        val resolved = rt.events("core.reminder.auto_resolved").filter { pluginOf(it) == "sedentary" }
        val tolerance = 90.seconds.inWholeMilliseconds
        val merge = CoreDefaults.MERGE_WINDOW.inWholeMilliseconds
        println("E2E sedentary reminders: ${sedentary.map { hhmm(it.at) }}")
        println("E2E auto-resolved: ${resolved.map { hhmm(it.at) }}")

        for ((start, end) in longBouts) {
            val threshold = t(start) + SedentaryDefaults.THRESHOLD.inWholeMilliseconds
            val inBout = sedentary.filter { it.at in t(start)..t(end) }
            assertWithMessage("first reminder of the bout from $start").that(inBout.firstOrNull()?.at)
                .isIn(Range.closed(threshold - merge - tolerance, threshold + tolerance))
            assertWithMessage("auto-resolution after the bout from $start").that(resolved.count { it.at in t(end)..t(end) + 3.minutes.inWholeMilliseconds })
                .isEqualTo(1)
        }
        assertWithMessage("no sedentary reminder outside the long bouts (lunch, the evening)")
            .that(sedentary.filterNot { e -> longBouts.any { (s, end) -> e.at in t(s)..t(end) + tolerance } }.map { hhmm(it.at) }).isEmpty()
        assertThat(resolved).hasSize(longBouts.size)
        assertWithMessage("the 30 s stand is no break").that(rt.events("sedentary.break").map { it.at }.none { it in t("11:28")..t("11:35") }).isTrue()

        val merged = fired.filter { (it.payload["mergedWith"] as? JsonArray)?.isNotEmpty() == true }
        assertThat(merged.map { pluginOf(it) }.toSet()).containsExactly("sedentary", "hydration")
        assertThat(rt.presenter.shown.filter { it.reminderIds.size == 2 }).isNotEmpty()

        val rounds = rt.events("hydration.round_started")
        assertThat(rounds.size).isAtLeast(8)
        rounds.zipWithNext().forEach { (a, b) ->
            assertWithMessage("gap before the round at ${hhmm(b.at)}").that(b.at - a.at)
                .isAtLeast(HydrationDefaults.MIN_GAP.inWholeMilliseconds - merge - tolerance)
        }
        val ends = rt.events("hydration.round_ended").map { (it.payload["reason"] as JsonPrimitive).content }
        assertThat(ends.toSet()).containsExactly("no_response")
        assertThat(ends.size).isAtLeast(rounds.size - 1)
        assertThat(rt.events("hydration.round_follow_up").size).isAtLeast(rounds.size - 1)
        assertThat(drinks.size).isAtLeast(2 * rounds.size - 2)
        assertThat(metric("hydration.response_rate")).isEqualTo(0.0)
        assertThat(fired.all { it.at in t("08:30")..t("18:30") }).isTrue()

        // scenario totals: 475.5 min sitting + 30 min lying, 68 min active, 26.5 min standing
        assertThat(metric("sedentary.sitting_time") / MIN).isIn(Range.closed(500.0, 512.0))
        assertThat(metric("sedentary.active_time") / MIN).isIn(Range.closed(65.0, 71.0))
        assertThat(metric("sedentary.standing_time") / MIN).isIn(Range.closed(21.0, 29.0))
        assertThat(metric("sedentary.breaks_count")).isEqualTo(8.0)
        assertThat(metric("sedentary.long_bouts_count")).isIn(Range.closed(7.0, 9.0))
        assertThat(metric("sedentary.longest_bout") / MIN).isIn(Range.closed(83.0, 87.0))
        assertThat(metric("hydration.intake")).isEqualTo(0.0)
        assertThat(rt.events("sedentary.reminder_complied").size).isIn(Range.closed(2, 4))
    }

    private companion object {
        const val MIN = 60_000.0
    }
}
