package com.yusuaois.stillalive.feature.safety

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.DndWindow
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
import com.yusuaois.stillalive.core.pluginapi.ContactChannel
import com.yusuaois.stillalive.core.pluginapi.ContactMessage
import com.yusuaois.stillalive.core.pluginapi.ContactResult
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Test
import kotlin.time.Duration.Companion.minutes

/** The safety check on the virtual clock, with the default routine 08:00–22:00. */
@OptIn(ExperimentalCoroutinesApi::class)
class SafetyScenarioTest {

    private class RecordingContacts : ContactChannel {
        val sent = mutableListOf<ContactMessage>()
        override suspend fun send(message: ContactMessage): ContactResult = ContactResult.Sent.also { sent += message }
    }

    private fun at(time: String) = TestRuntime.at("2026-11-21T$time")

    private suspend fun TestScope.runtime(
        start: String = "09:00",
        contacts: ContactChannel = RecordingContacts(),
        demo: Boolean = true,
        dnd: List<DndWindow> = emptyList(),
    ): TestRuntime {
        val rt = TestRuntime(this, plugins = listOf(SafetyPluginFactory), contacts = contacts)
        rt.settings.set(SafetyManifest.ID, SafetySettings.ENABLED, JsonPrimitive(true))
        if (dnd.isNotEmpty()) rt.settings.set(PluginId.CORE, "dnd_windows", JsonPrimitive(DndWindow.encode(dnd)))
        if (!demo) {
            rt.settings.set(SafetyManifest.ID, SafetySettings.DEMO_MODE, JsonPrimitive(false))
            rt.settings.set(SafetyManifest.ID, SafetySettings.CONTACT_NAME, JsonPrimitive("Anna"))
            rt.settings.set(SafetyManifest.ID, SafetySettings.CONTACT_PHONE, JsonPrimitive("+49 151 2345678"))
        }
        rt.startSynthetic(at(start))
        rt.session.recorder.record(at(start), ActivityClass.SITTING, Posture.SEDENTARY, 1f)
        rt.session.liveness.signal(at(start), "MOTION")
        rt.scope.testScheduler.runCurrent()
        return rt
    }

    private fun TestRuntime.status() = session.hub.state(SafetyIds.STATUS).value.value
    private suspend fun TestRuntime.safetyEvents(type: String) = events(type)

    @Test
    fun `no sign of life - ask, alarm, then contact`() = runTest {
        val rt = runtime()
        rt.advanceTo(at("10:59"))
        assertThat(rt.status()).isEqualTo("WATCHING")
        assertThat(rt.presenter.shown).isEmpty()

        rt.advanceTo(at("11:00:30"))
        val ask = rt.presenter.shown.single()
        assertThat(ask.title.english).isEqualTo("Are you OK?")
        assertThat(ask.priority).isEqualTo(Priority.CRITICAL)
        assertThat(ask.fullScreen).isFalse()
        assertThat(ask.actions.map { it.label.english }).containsExactly("I'm OK")
        assertThat(rt.status()).isEqualTo("CHECKING")
        assertThat(rt.safetyEvents("safety.check_started").single().payload.getValue("since").jsonPrimitive.long).isEqualTo(at("09:00"))

        rt.advanceTo(at("11:10:30"))
        assertThat(rt.presenter.shown.last().fullScreen).isTrue()
        assertThat(rt.status()).isEqualTo("ALERTING")

        rt.advanceTo(at("11:20:30"))
        assertThat(rt.status()).isEqualTo("CONTACTED")
        val contact = rt.safetyEvents("safety.contact").single().payload
        assertThat(contact.getValue("demo").jsonPrimitive.boolean).isTrue()
        assertThat(contact.getValue("result").jsonPrimitive.content).isEqualTo("DEMO")
        assertThat(contact.getValue("text").jsonPrimitive.content).contains("since 09:00")
        assertThat(rt.presenter.shown.last().title.english).startsWith("Demo: SMS to")
        assertThat(rt.alertSince()).isNull()
        assertThat(rt.events("core.reminder.escalated").map { it.payload.getValue("reason").jsonPrimitive.content }).containsExactly("FULL_SCREEN", "CONTACT").inOrder()
    }

    private suspend fun TestRuntime.alertSince(): Double? =
        session.hub.query(MetricQuery(SafetyIds.ALERT_SINCE, TimeRange.Today, agg = Aggregation.LAST)).value

    @Test
    fun `the platform alarm needs its own consent - sent at step 3, cleared by I'm OK`() = runTest {
        val rt = runtime()
        rt.settings.set(SafetyManifest.ID, SafetySettings.ALERT_PLATFORM, JsonPrimitive(true))
        rt.advanceTo(at("11:20:30"))
        assertThat(rt.status()).isEqualTo("CONTACTED")
        assertThat(rt.alertSince()).isEqualTo(at("09:00").toDouble())
        rt.session.engine.onUserAction(rt.presenter.shown.first { it.title.english == "Are you OK?" }.reminderIds.single(), SafetyIds.BUTTON_OK)
        rt.advanceTo(at("11:22"))
        assertThat(rt.alertSince()).isEqualTo(0.0)
    }

    @Test
    fun `withdrawing the platform consent during an alarm clears it once - nothing is sent afterwards`() = runTest {
        val rt = runtime()
        rt.settings.set(SafetyManifest.ID, SafetySettings.ALERT_PLATFORM, JsonPrimitive(true))
        rt.advanceTo(at("11:20:30"))
        assertThat(rt.alertSince()).isEqualTo(at("09:00").toDouble())
        rt.settings.set(SafetyManifest.ID, SafetySettings.ALERT_PLATFORM, JsonPrimitive(false))
        rt.advanceTo(at("11:21"))
        assertThat(rt.alertSince()).isEqualTo(0.0)
        rt.advanceTo(at("11:30"))
        rt.session.liveness.signal(at("11:30"), "STEPS")
        rt.advanceTo(at("11:31"))
        assertThat(rt.safetyEvents("safety.check_ended")).hasSize(1)
        val after = TimeRange.Absolute(at("11:21:30"), at("11:32"))
        assertThat(rt.session.hub.query(MetricQuery(SafetyIds.ALERT_SINCE, after, agg = Aggregation.LAST)).value).isNull()
    }

    @Test
    fun `off the body the threshold is one and a half times longer - the watch goes on`() = runTest {
        val rt = runtime()
        rt.session.recorder.record(at("09:00"), ActivityClass.OFF_BODY, Posture.UNKNOWN, 1f, placement = "OFF_BODY")
        rt.advanceTo(at("11:01"))
        assertThat(rt.status()).isEqualTo("WATCHING")
        rt.advanceTo(at("12:00:30"))
        val started = rt.safetyEvents("safety.check_started").single().payload
        assertThat(started.getValue("thresholdMs").jsonPrimitive.long).isEqualTo(3 * 3_600_000L)
        assertThat(started.getValue("offBody").jsonPrimitive.boolean).isTrue()
        assertThat(rt.status()).isEqualTo("CHECKING")
    }

    @Test
    fun `picked up again - the usual threshold applies`() = runTest {
        val rt = runtime()
        rt.session.recorder.record(at("09:00"), ActivityClass.OFF_BODY, Posture.UNKNOWN, 1f, placement = "OFF_BODY")
        rt.advanceTo(at("10:30"))
        rt.session.recorder.record(at("10:30"), ActivityClass.SITTING, Posture.SEDENTARY, 1f, placement = "POCKET")
        rt.advanceTo(at("11:00:30"))
        assertThat(rt.safetyEvents("safety.check_started").single().payload.getValue("thresholdMs").jsonPrimitive.long).isEqualTo(2 * 3_600_000L)
    }

    @Test
    fun `debug test - the three steps at once, minutes apart - only from the debug origin`() = runTest {
        val rt = runtime()
        rt.advanceTo(at("09:20"))
        val args = buildJsonObject { put("stepMinutes", 2) }
        val refused = rt.session.host.invokeAction(SafetyManifest.ID, PluginAction(SafetyIds.ACTION_DEBUG_CHECK, args, ActionOrigin.WIDGET))
        assertThat(refused).isInstanceOf(com.yusuaois.stillalive.core.pluginapi.ActionResult.Failed::class.java)
        assertThat(rt.status()).isEqualTo("WATCHING")

        rt.session.host.invokeAction(SafetyManifest.ID, PluginAction(SafetyIds.ACTION_DEBUG_CHECK, args, ActionOrigin.DEBUG))
        rt.advanceTo(at("09:20:10"))
        assertThat(rt.presenter.shown.single().title.english).isEqualTo("Are you OK?")
        val started = rt.safetyEvents("safety.check_started").single().payload
        assertThat(started.getValue("debug").jsonPrimitive.boolean).isTrue()
        assertThat(started.getValue("lastSign").jsonPrimitive.long).isEqualTo(at("09:00"))
        rt.advanceTo(at("09:22:30"))
        assertThat(rt.status()).isEqualTo("ALERTING")
        rt.advanceTo(at("09:24:30"))
        assertThat(rt.status()).isEqualTo("CONTACTED")
    }

    @Test
    fun `a sign of life after the question ends the check at once`() = runTest {
        val rt = runtime()
        rt.advanceTo(at("11:03"))
        val id = rt.presenter.shown.single().notificationId
        rt.session.liveness.signal(at("11:03"), "STEPS")
        rt.advanceTo(at("11:30"))
        assertThat(rt.presenter.cancelled).contains(id)
        assertThat(rt.presenter.shown).hasSize(1)
        assertThat(rt.safetyEvents("safety.check_ended").single().payload.getValue("reason").jsonPrimitive.content).isEqualTo("signal")
        assertThat(rt.status()).isEqualTo("WATCHING")
        assertThat(rt.safetyEvents("safety.contact")).isEmpty()
    }

    @Test
    fun `I'm OK ends the check and restarts the silence`() = runTest {
        val rt = runtime()
        rt.advanceTo(at("11:12"))
        rt.session.engine.onUserAction(rt.presenter.shown.first().reminderIds.single(), SafetyIds.BUTTON_OK)
        rt.advanceTo(at("13:11"))
        assertThat(rt.safetyEvents("safety.check_ended").single().payload.getValue("reason").jsonPrimitive.content).isEqualTo("im_ok")
        assertThat(rt.safetyEvents("safety.check_ended").single().payload.getValue("step").jsonPrimitive.content).isEqualTo("2")
        assertThat(rt.safetyEvents("safety.check_started")).hasSize(1)
        rt.advanceTo(at("13:13"))
        assertThat(rt.safetyEvents("safety.check_started")).hasSize(2)
    }

    @Test
    fun `do not disturb only defers the question - the silence keeps counting`() = runTest {
        val rt = runtime(dnd = listOf(DndWindow("Meeting", "10:00", "12:00")))
        rt.advanceTo(at("10:30"))
        assertThat(rt.status()).isEqualTo("DO_NOT_DISTURB")
        rt.advanceTo(at("11:59"))
        assertThat(rt.safetyEvents("safety.check_started")).isEmpty()
        assertThat(rt.presenter.shown).isEmpty()
        rt.advanceTo(at("12:00:30"))
        val started = rt.safetyEvents("safety.check_started").single()
        assertThat(started.at).isEqualTo(at("12:00"))
        assertThat(started.payload.getValue("since").jsonPrimitive.long).isEqualTo(at("09:00"))
        assertThat(rt.presenter.shown.single().body.english).contains("since 09:00")
        rt.advanceTo(at("12:09:30"))
        assertThat(rt.status()).isEqualTo("CHECKING")
        rt.advanceTo(at("12:10:30"))
        assertThat(rt.status()).isEqualTo("ALERTING")
        rt.advanceTo(at("12:19:30"))
        assertThat(rt.safetyEvents("safety.contact")).isEmpty()
        rt.advanceTo(at("12:20:30"))
        assertThat(rt.status()).isEqualTo("CONTACTED")
        assertThat(rt.safetyEvents("safety.contact").single().payload.getValue("text").jsonPrimitive.content).contains("since 09:00")
    }

    @Test
    fun `a window that ends before the threshold does not delay the check`() = runTest {
        val rt = runtime(dnd = listOf(DndWindow("Call", "09:30", "10:00")))
        rt.advanceTo(at("09:45"))
        assertThat(rt.status()).isEqualTo("DO_NOT_DISTURB")
        rt.advanceTo(at("10:59"))
        assertThat(rt.status()).isEqualTo("WATCHING")
        assertThat(rt.safetyEvents("safety.check_started")).isEmpty()
        rt.advanceTo(at("11:00:30"))
        val started = rt.safetyEvents("safety.check_started").single()
        assertThat(started.at).isEqualTo(at("11:00"))
        assertThat(started.payload.getValue("since").jsonPrimitive.long).isEqualTo(at("09:00"))
    }

    @Test
    fun `a sign of life during do not disturb restarts the silence`() = runTest {
        val rt = runtime(dnd = listOf(DndWindow("Meeting", "10:00", "12:00")))
        rt.advanceTo(at("10:30"))
        rt.session.liveness.signal(at("10:30"), "SCREEN")
        rt.advanceTo(at("12:29"))
        assertThat(rt.safetyEvents("safety.check_started")).isEmpty()
        rt.advanceTo(at("12:30:30"))
        assertThat(rt.safetyEvents("safety.check_started").single().payload.getValue("since").jsonPrimitive.long).isEqualTo(at("10:30"))
    }

    @Test
    fun `nothing during a pause`() = runTest {
        val rt = runtime()
        rt.advanceTo(at("10:59"))
        rt.session.host.invokeAction(SafetyManifest.ID, PluginAction(SafetyIds.ACTION_PAUSE, buildJsonObject { put("reason", "AWAY"); put("minutes", 120) }, ActionOrigin.WIDGET))
        rt.advanceTo(at("12:00"))
        assertThat(rt.status()).isEqualTo("PAUSED")
        rt.session.liveness.signal(at("12:30"), "SCREEN")
        assertThat(rt.safetyEvents("safety.check_started")).isEmpty()
        rt.advanceTo(at("14:58"))
        assertThat(rt.safetyEvents("safety.check_started")).isEmpty()
        rt.advanceTo(at("15:01"))
        val started = rt.safetyEvents("safety.check_started").single().payload
        assertThat(started.getValue("since").jsonPrimitive.long).isEqualTo(at("12:59"))
        assertThat(started.getValue("lastSign").jsonPrimitive.long).isEqualTo(at("12:30"))
        assertThat(rt.presenter.shown.last().body.english).contains("since 12:30")
    }

    @Test
    fun `sensing off is not silence`() = runTest {
        val rt = runtime()
        rt.session.recorder.stop(at("09:30"))
        rt.advanceTo(at("12:00"))
        assertThat(rt.status()).isEqualTo("SENSING_OFF")
        rt.session.recorder.record(at("12:00"), ActivityClass.SITTING, Posture.SEDENTARY, 1f)
        rt.advanceTo(at("13:58"))
        assertThat(rt.safetyEvents("safety.check_started")).isEmpty()
        rt.advanceTo(at("14:01"))
        assertThat(rt.safetyEvents("safety.check_started")).hasSize(1)
    }

    @Test
    fun `demo mode never sends - with demo off the contact gets only the time`() = runTest {
        val demoContacts = RecordingContacts()
        val demo = runtime(contacts = demoContacts)
        demo.advanceTo(at("11:25"))
        assertThat(demoContacts.sent).isEmpty()

        val realContacts = RecordingContacts()
        val real = runtime(contacts = realContacts, demo = false)
        real.advanceTo(at("11:25"))
        val message = realContacts.sent.single()
        assertThat(message.name).isEqualTo("Anna")
        assertThat(message.phone).isEqualTo("+491512345678")
        assertThat(message.text.english).contains("since 09:00")
        assertThat(message.text.resolve("de")).contains("Seit 09:00")
        assertThat(message.text.resolve("zh")).contains("自 09:00 起")
        message.text.values.values.forEach { assertThat(it).doesNotContainMatch("(?i)lat|lon|location|steps|heart|standort|位置|步") }
        assertThat(real.safetyEvents("safety.contact").single().payload.getValue("result").jsonPrimitive.content).isEqualTo("SENT")
    }

    private suspend fun TestRuntime.battery(level: Double, time: String) {
        advanceTo(at(time))
        session.hub.pushPoint(MetricPoint(SafetyIds.BATTERY, at(time), level))
        scope.testScheduler.runCurrent()
    }

    private suspend fun TestRuntime.power(value: String, time: String) {
        advanceTo(at(time))
        session.hub.setState(SafetyIds.CHARGING, value, at(time))
        scope.testScheduler.runCurrent()
    }

    private fun TestRuntime.batteryWarnings() = presenter.shown.filter { it.title.english.startsWith("Battery at") }

    @Test
    fun `low battery - one warning per discharge, gone when plugged in, never the contact`() = runTest {
        val rt = runtime()
        rt.power("UNPLUGGED", "09:00")
        rt.battery(0.40, "09:01")
        rt.battery(0.16, "09:30")
        assertThat(rt.batteryWarnings()).isEmpty()
        rt.battery(0.15, "09:45")
        val warning = rt.batteryWarnings().single()
        assertThat(warning.title.english).isEqualTo("Battery at 15 % — please charge your phone")
        assertThat(warning.body.english).contains("the safety check cannot work")
        assertThat(warning.priority).isEqualTo(Priority.HIGH)
        assertThat(rt.safetyEvents("safety.battery_low").single().payload.getValue("level").jsonPrimitive.content).isEqualTo("0.15")
        rt.battery(0.14, "09:50")
        rt.battery(0.12, "10:00")
        assertThat(rt.batteryWarnings()).hasSize(1)
        rt.power("AC", "10:05")
        assertThat(rt.presenter.cancelled).contains(warning.notificationId)
        rt.battery(0.30, "10:30")
        rt.power("UNPLUGGED", "10:31")
        rt.battery(0.15, "10:55")
        assertThat(rt.batteryWarnings()).hasSize(2)
        assertThat(rt.safetyEvents("safety.contact")).isEmpty()
    }

    @Test
    fun `low battery - no warning while the check is off or while charging`() = runTest {
        val off = TestRuntime(this, plugins = listOf(SafetyPluginFactory))
        off.startSynthetic(at("09:00"))
        off.power("UNPLUGGED", "09:00")
        off.battery(0.10, "09:10")
        assertThat(off.batteryWarnings()).isEmpty()

        val charging = runtime()
        charging.power("USB", "09:00")
        charging.battery(0.10, "09:10")
        assertThat(charging.batteryWarnings()).isEmpty()
    }

    @Test
    fun `off by default`() = runTest {
        val rt = TestRuntime(this, plugins = listOf(SafetyPluginFactory))
        rt.startSynthetic(at("09:00"))
        rt.session.recorder.record(at("09:00"), ActivityClass.SITTING, Posture.SEDENTARY, 1f)
        rt.advanceTo(at("15:00"), step = 1.minutes)
        assertThat(rt.status()).isEqualTo("OFF")
        assertThat(rt.presenter.shown).isEmpty()
    }
}
