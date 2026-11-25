package com.yusuaois.stillalive.feature.hydration

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Test
import java.time.LocalDate
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The drink reminder flow on the virtual clock, with the default awake window 07:00–23:00. */
@OptIn(ExperimentalCoroutinesApi::class)
class HydrationScenarioTest {

    private fun at(time: String, day: String = "2026-11-21") = TestRuntime.at("${day}T$time")

    /** Starts the plugin with adaptive timing off and no do-not-disturb windows, so reminder times are fixed. */
    private suspend fun TestScope.runtime(start: String, mode: ReminderMode = ReminderMode.STANDARD, day: String = "2026-11-21"): TestRuntime {
        val rt = TestRuntime(this, plugins = listOf(HydrationPluginFactory))
        rt.settings.set(HydrationManifest.ID, HydrationSettings.MODE, JsonPrimitive(mode.name))
        rt.settings.set(HydrationManifest.ID, HydrationSettings.ADAPTIVE_TIMING, JsonPrimitive(false))
        rt.settings.set(com.yusuaois.stillalive.core.model.id.PluginId.CORE, "dnd_windows", JsonPrimitive("[]"))
        rt.startSynthetic(at(start, day))
        return rt
    }

    private suspend fun TestRuntime.metric(metric: MetricId, range: TimeRange = TimeRange.Today) = session.hub.query(MetricQuery(metric, range)).value
    private suspend fun TestRuntime.last(metric: MetricId) = session.hub.query(MetricQuery(metric, TimeRange.Today, agg = Aggregation.LAST)).value
    private fun TestRuntime.visibleTitles() = presenter.visible.map { it.title.english }
    private fun TestRuntime.lastShownId() = presenter.shown.last().reminderIds.single()
    private suspend fun TestRuntime.ended() = events("hydration.round_ended").map { it.payload.getValue("reason").jsonPrimitive.content }
    private suspend fun TestRuntime.intake(ml: Int, origin: ActionOrigin = ActionOrigin.WIDGET) =
        session.host.invokeAction(HydrationManifest.ID, PluginAction("intake", buildJsonObject { put("ml", ml) }, origin))

    @Test
    fun `no answer - one follow-up after 15 min - the round ends without a response`() = runTest {
        val rt = runtime("07:00")
        rt.advanceTo(at("08:01"))
        val first = rt.presenter.shown.single()
        assertThat(first.title.english).isEqualTo("Time for a drink")
        assertThat(first.actions.map { it.label.english }).containsExactly("Log 250 ml", "Later (15 min)", "Ignore").inOrder()
        assertThat(rt.events("hydration.round_started")).hasSize(1)
        assertThat(rt.session.hub.state(HydrationIds.REMINDER_REASON).value.value).isEqualTo("WAITING")

        rt.advanceTo(at("08:16"))
        val followUp = rt.presenter.shown.last()
        assertThat(rt.presenter.shown).hasSize(2)
        assertThat(followUp.actions.map { it.label.english }).containsExactly("Log 250 ml", "Ignore").inOrder()
        assertThat(rt.visibleTitles()).containsExactly("Still time for a drink")
        assertThat(rt.events("hydration.round_follow_up").single().payload.getValue("cause").jsonPrimitive.content).isEqualTo("no_response")

        rt.advanceTo(at("08:31"))
        assertThat(rt.presenter.visible).isEmpty()
        val end = rt.events("hydration.round_ended").single().payload
        assertThat(end.getValue("reason").jsonPrimitive.content).isEqualTo("no_response")
        assertThat(end.getValue("followUp").jsonPrimitive.boolean).isTrue()
        rt.advanceTo(at("08:59"))
        assertThat(rt.presenter.shown).hasSize(2)
        rt.advanceTo(at("09:01"))
        assertThat(rt.events("hydration.round_started")).hasSize(2)
        assertThat(rt.metric(HydrationIds.ROUNDS)).isEqualTo(2.0)
        assertThat(rt.metric(HydrationIds.RESPONSE_RATE)).isEqualTo(0.0)
    }

    @Test
    fun `ignore ends the round at once - no follow-up`() = runTest {
        val rt = runtime("07:00")
        rt.advanceTo(at("08:01"))
        rt.session.engine.onUserAction(rt.lastShownId(), "ignore")
        rt.advanceTo(at("08:45"))
        assertThat(rt.presenter.shown).hasSize(1)
        assertThat(rt.ended()).containsExactly("ignored")
        assertThat(rt.events("hydration.round_ended").single().payload.getValue("followUp").jsonPrimitive.boolean).isFalse()
        assertThat(rt.session.engine.active.value.single { it.plugin == HydrationManifest.ID }.at).isEqualTo(at("09:00"))
    }

    @Test
    fun `later uses up the follow-up`() = runTest {
        val rt = runtime("07:00")
        rt.advanceTo(at("08:05"))
        rt.session.engine.onUserAction(rt.lastShownId(), "later")
        rt.advanceTo(at("08:19"))
        assertThat(rt.presenter.shown).hasSize(1)
        assertThat(rt.session.hub.state(HydrationIds.REMINDER_REASON).value.value).isEqualTo("FOLLOW_UP")
        rt.advanceTo(at("08:21"))
        val followUp = rt.presenter.shown.last()
        assertThat(rt.presenter.shown).hasSize(2)
        assertThat(followUp.actions.map { it.label.english }).containsExactly("Log 250 ml", "Ignore").inOrder()
        assertThat(rt.events("hydration.round_follow_up").single().payload.getValue("cause").jsonPrimitive.content).isEqualTo("later")
        rt.advanceTo(at("08:25"))
        rt.session.engine.onUserAction(rt.lastShownId(), "log")
        rt.advanceBy(1.seconds)
        assertThat(rt.ended()).containsExactly("logged")
        assertThat(rt.metric(HydrationIds.RESPONSE_RATE)).isEqualTo(1.0)
    }

    @Test
    fun `later then no answer - the round ends without a response`() = runTest {
        val rt = runtime("07:00")
        rt.advanceTo(at("08:05"))
        rt.session.engine.onUserAction(rt.lastShownId(), "later")
        rt.advanceTo(at("08:36"))
        assertThat(rt.ended()).containsExactly("no_response")
        assertThat(rt.presenter.shown).hasSize(2)
        assertThat(rt.metric(HydrationIds.RESPONSE_RATE)).isEqualTo(0.0)
    }

    @Test
    fun `a drink from Home ends the round and withdraws the notification`() = runTest {
        val rt = runtime("07:00")
        rt.advanceTo(at("08:10"))
        assertThat(rt.intake(150)).isEqualTo(ActionResult.Done)
        rt.advanceBy(1.seconds)
        assertThat(rt.presenter.visible).isEmpty()
        val end = rt.events("hydration.round_ended").single().payload
        assertThat(end.getValue("reason").jsonPrimitive.content).isEqualTo("logged")
        assertThat(end.getValue("responseMs").jsonPrimitive.long).isEqualTo(10.minutes.inWholeMilliseconds)
        rt.advanceTo(at("08:30"))
        assertThat(rt.presenter.shown).hasSize(1)
        assertThat(rt.metric(HydrationIds.RESPONSE_RATE)).isEqualTo(1.0)
        assertThat(rt.last(HydrationIds.NEXT_REMINDER)).isEqualTo(at("09:10").toDouble())
    }

    @Test
    fun `the Log button records a glass without opening the app`() = runTest {
        val rt = runtime("07:00")
        rt.advanceTo(at("08:01"))
        rt.session.engine.onUserAction(rt.lastShownId(), "log")
        rt.advanceBy(1.seconds)
        val intake = rt.events("hydration.intake").single().payload
        assertThat(intake.getValue("ml").jsonPrimitive.int).isEqualTo(250)
        assertThat(intake.getValue("source").jsonPrimitive.content).isEqualTo("NOTIFICATION")
        assertThat(rt.ended()).containsExactly("logged")
        assertThat(rt.metric(HydrationIds.PROGRESS)).isEqualTo(250.0 / 2_000)
    }

    @Test
    fun `standard plans a fixed hour after wake-up or the last drink`() = runTest {
        val std = runtime("07:00", ReminderMode.STANDARD)
        assertThat(std.last(HydrationIds.NEXT_REMINDER)).isEqualTo(at("08:00").toDouble())
        assertThat(std.session.hub.state(HydrationIds.REMINDER_REASON).value.value).isEqualTo("STANDARD_INTERVAL")
    }

    @Test
    fun `smart plans from the deficit and reacts to the last 30 minutes`() = runTest {
        val smart = runtime("07:00", ReminderMode.SMART)
        assertThat(smart.last(HydrationIds.NEXT_REMINDER)).isEqualTo(at("09:00").toDouble())
        smart.advanceTo(at("07:30"))
        var t = at("07:30")
        while (t < at("08:00")) {
            smart.session.hub.pushPoint(MetricPoint(HydrationIds.STEPS, t, 5.0))
            t += 5_000
        }
        smart.advanceTo(at("08:00") + 1_000)
        assertThat(smart.last(HydrationIds.NEXT_REMINDER)!!.toLong()).isLessThan(at("08:10"))
        assertThat(smart.session.hub.state(HydrationIds.REMINDER_REASON).value.value).isEqualTo("SMART_ACTIVE")
        assertThat(smart.last(HydrationIds.ACTIVITY_EXTRA)).isEqualTo(108.0)
        assertThat(smart.last(HydrationIds.GOAL)).isEqualTo(2_000.0)
    }

    @Test
    fun `blocked notifications start no round and do not count`() = runTest {
        val rt = runtime("07:00")
        rt.presenter.blockedReason = "notifications_disabled"
        rt.advanceTo(at("08:30"))
        assertThat(rt.events("hydration.round_started")).isEmpty()
        assertThat(rt.metric(HydrationIds.ROUNDS) ?: 0.0).isEqualTo(0.0)
        assertThat(rt.metric(HydrationIds.RESPONSE_RATE)).isNull()
    }

    @Test
    fun `correcting or deleting a drink updates intake, completion and response rate`() = runTest {
        val rt = runtime("07:00")
        rt.advanceTo(at("08:20"))
        rt.intake(250)
        rt.advanceTo(at("09:00"))
        rt.intake(500)
        rt.advanceBy(1.seconds)
        assertThat(rt.metric(HydrationIds.INTAKE)).isEqualTo(750.0)
        assertThat(rt.metric(HydrationIds.PROGRESS)).isEqualTo(0.375)
        assertThat(rt.metric(HydrationIds.RESPONSE_RATE)).isEqualTo(1.0)

        val (first, second) = rt.events("hydration.intake")
        val edit = rt.session.host.invokeAction(
            HydrationManifest.ID,
            PluginAction("edit_intake", buildJsonObject { put("id", first.id); put("at", at("08:40")); put("value", 400) }, ActionOrigin.WIDGET),
        )
        assertThat(edit).isEqualTo(ActionResult.Done)
        rt.advanceBy(1.seconds)
        assertThat(rt.metric(HydrationIds.INTAKE)).isEqualTo(900.0)
        assertThat(rt.metric(HydrationIds.PROGRESS)).isEqualTo(0.45)
        assertThat(rt.metric(HydrationIds.RESPONSE_RATE)).isEqualTo(0.0)
        assertThat(rt.events("hydration.intake").first().payload.getValue("source").jsonPrimitive.content).isEqualTo("DASHBOARD")

        val delete = rt.session.host.invokeAction(HydrationManifest.ID, PluginAction("delete_intake", buildJsonObject { put("id", second.id) }, ActionOrigin.WIDGET))
        assertThat(delete).isEqualTo(ActionResult.Done)
        rt.advanceBy(1.seconds)
        assertThat(rt.metric(HydrationIds.INTAKE)).isEqualTo(400.0)
        assertThat(rt.metric(HydrationIds.PROGRESS)).isEqualTo(0.2)

        val future = rt.session.host.invokeAction(
            HydrationManifest.ID, PluginAction("edit_intake", buildJsonObject { put("id", first.id); put("at", at("23:00")); put("value", 100) }, ActionOrigin.WIDGET),
        )
        assertThat(future).isInstanceOf(ActionResult.Failed::class.java)
        val gone = rt.session.host.invokeAction(HydrationManifest.ID, PluginAction("delete_intake", buildJsonObject { put("id", second.id) }, ActionOrigin.WIDGET))
        assertThat(gone).isInstanceOf(ActionResult.Failed::class.java)
    }

    @Test
    fun `changing the goal updates the completion rate at once`() = runTest {
        val rt = runtime("09:00")
        rt.intake(500)
        rt.advanceBy(1.seconds)
        assertThat(rt.metric(HydrationIds.PROGRESS)).isEqualTo(0.25)
        rt.settings.set(HydrationManifest.ID, HydrationSettings.GOAL, JsonPrimitive(2_500))
        rt.advanceBy(1.seconds)
        assertThat(rt.metric(HydrationIds.PROGRESS)).isEqualTo(0.2)
        assertThat(rt.last(HydrationIds.GOAL)).isEqualTo(2_500.0)
    }

    @Test
    fun `a round past midnight counts for the day of its first reminder`() = runTest {
        val rt = runtime("07:00", day = "2026-11-22")
        val hub = rt.session.hub
        hub.appendEvent(Event(type = HydrationIds.ROUND_STARTED, at = at("23:50", "2026-11-21"), source = HydrationManifest.ID, payload = buildJsonObject { put("mode", "STANDARD"); put("reason", "STANDARD_INTERVAL") }))
        hub.appendEvent(Event(type = HydrationIds.INTAKE_EVENT, at = at("00:10", "2026-11-22"), source = HydrationManifest.ID, payload = buildJsonObject { put("ml", 250); put("source", "DASHBOARD") }))
        assertThat(rt.metric(HydrationIds.RESPONSE_RATE, TimeRange.Yesterday)).isEqualTo(1.0)
        assertThat(rt.metric(HydrationIds.ROUNDS, TimeRange.Yesterday)).isEqualTo(1.0)
        assertThat(rt.metric(HydrationIds.RESPONSE_RATE, TimeRange.Absolute(at("00:00", "2026-11-22"), at("07:00", "2026-11-22")))).isNull()
    }

    @Test
    fun `the daily review of a DST day covers its 23 local hours`() = runTest {
        val rt = runtime("09:00", day = "2026-03-30")
        val zone = rt.zone
        val dayStart = LocalDate.parse("2026-03-29").atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = LocalDate.parse("2026-03-30").atStartOfDay(zone).toInstant().toEpochMilli()
        assertThat(dayEnd - dayStart).isEqualTo(23 * 3_600_000L)
        val hub = rt.session.hub
        for ((time, ml) in listOf("00:30" to 200, "23:30" to 300)) {
            hub.appendEvent(Event(type = HydrationIds.INTAKE_EVENT, at = at(time, "2026-03-29"), source = HydrationManifest.ID, payload = buildJsonObject { put("ml", ml); put("source", "DASHBOARD") }))
        }
        hub.appendEvent(Event(type = HydrationIds.INTAKE_EVENT, at = at("00:15", "2026-03-30"), source = HydrationManifest.ID, payload = buildJsonObject { put("ml", 999); put("source", "DASHBOARD") }))
        val day = TimeRange.Absolute(dayStart, dayEnd)
        assertThat(rt.metric(HydrationIds.INTAKE, day)).isEqualTo(500.0)
        assertThat(rt.metric(HydrationIds.PROGRESS, day)).isEqualTo(0.25)
    }

    @Test
    fun `a large deficit in smart mode raises the priority and uses the stronger text`() = runTest {
        val rt = runtime("07:00", ReminderMode.SMART)
        rt.advanceTo(at("09:01"))
        rt.session.engine.onUserAction(rt.lastShownId(), "ignore")
        rt.advanceTo(at("11:40"))
        val strong = rt.presenter.shown.filter { it.priority == Priority.HIGH }
        assertThat(strong).isNotEmpty()
        assertThat(strong.first().title.english).isEqualTo("Time to catch up on drinking")
        assertThat(rt.presenter.shown.first().priority).isEqualTo(Priority.NORMAL)
    }
}
