package com.yusuaois.stillalive.core.runtime

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/**
 * Changes the person causes count as signs of life (a call answered, placed or ended, media started or stopped, a
 * headset connected or disconnected); lasting states and a ringing phone do not.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LivenessTrackerTest {

    private fun at(time: String) = TestRuntime.at("2026-11-21T$time")

    private suspend fun TestRuntime.set(state: StateId, value: String, time: String) {
        advanceTo(at(time))
        session.hub.setState(state, value, at(time))
        scope.testScheduler.runCurrent()
    }

    private suspend fun TestRuntime.signals() = events("core.liveness.signal").map { it.at to it.payload.getValue("source").jsonPrimitive.content }

    private suspend fun TestRuntime.lastSignal(): Double? =
        session.hub.query(MetricQuery(CoreIds.LAST_SIGNAL_AT, TimeRange.Today, agg = Aggregation.LAST)).value

    @Test
    fun `a call counts when it begins and ends - ringing alone does not`() = runTest {
        val rt = TestRuntime(this)
        rt.startSynthetic(at("09:00"))
        rt.set(CoreIds.CALL, "IDLE", "09:00")
        rt.set(CoreIds.CALL, "RINGING", "09:10")
        rt.set(CoreIds.CALL, "IDLE", "09:11")
        assertThat(rt.signals()).isEmpty()
        rt.set(CoreIds.CALL, "RINGING", "09:20")
        rt.set(CoreIds.CALL, "IN_CALL", "09:21")
        rt.set(CoreIds.CALL, "IDLE", "09:40")
        assertThat(rt.signals()).containsExactly(at("09:21") to "CALL", at("09:40") to "CALL").inOrder()
    }

    @Test
    fun `media start and stop count - playing on does not`() = runTest {
        val rt = TestRuntime(this)
        rt.startSynthetic(at("09:00"))
        rt.set(CoreIds.MEDIA, "PLAYING", "09:00")
        rt.advanceTo(at("11:00"))
        assertThat(rt.signals()).isEmpty()
        assertThat(rt.lastSignal()).isNull()
        rt.set(CoreIds.MEDIA, "STOPPED", "11:00")
        rt.set(CoreIds.MEDIA, "PLAYING", "11:10")
        assertThat(rt.signals()).containsExactly(at("11:00") to "MEDIA", at("11:10") to "MEDIA").inOrder()
        assertThat(rt.lastSignal()).isEqualTo(at("11:10").toDouble())
    }

    @Test
    fun `a headset connected or disconnected counts - staying connected does not`() = runTest {
        val rt = TestRuntime(this)
        rt.startSynthetic(at("09:00"))
        rt.set(CoreIds.HEADSET, "NONE", "09:00")
        rt.set(CoreIds.HEADSET, "CONNECTED", "09:30")
        rt.advanceTo(at("12:00"))
        rt.set(CoreIds.HEADSET, "NONE", "12:00")
        assertThat(rt.signals()).containsExactly(at("09:30") to "HEADSET", at("12:00") to "HEADSET").inOrder()
    }

    @Test
    fun `the screen woken by the app's own full-screen alarm is no sign - unlocking later is`() = runTest {
        val rt = TestRuntime(this)
        rt.startSynthetic(at("09:00"))
        rt.set(CoreIds.SCREEN, "OFF", "09:00")
        rt.advanceTo(at("11:10"))
        rt.session.hub.appendEvent(
            com.yusuaois.stillalive.core.model.data.Event(
                type = com.yusuaois.stillalive.core.model.id.EventType("core.reminder.escalated"), at = at("11:10"),
                source = com.yusuaois.stillalive.core.model.id.PluginId.CORE,
                payload = kotlinx.serialization.json.buildJsonObject { put("reason", kotlinx.serialization.json.JsonPrimitive("FULL_SCREEN")) },
            ),
        )
        rt.scope.testScheduler.runCurrent()
        rt.set(CoreIds.SCREEN, "ON", "11:10:01")
        rt.set(CoreIds.SCREEN, "OFF", "11:10:03")
        rt.set(CoreIds.SCREEN, "UNLOCKED", "11:10:04")
        assertThat(rt.signals()).isEmpty()
        rt.set(CoreIds.SCREEN, "OFF", "11:10:20")
        rt.set(CoreIds.SCREEN, "UNLOCKED", "11:10:30")
        rt.set(CoreIds.SCREEN, "OFF", "11:20")
        rt.set(CoreIds.SCREEN, "UNLOCKED", "11:30")
        assertThat(rt.signals().map { it.first }).containsExactly(at("11:10:30"), at("11:30")).inOrder()
        assertThat(rt.lastSignal()).isEqualTo(at("11:30").toDouble())
    }

    @Test
    fun `a locked screen that comes on is no sign - another app's notification wakes it`() = runTest {
        val rt = TestRuntime(this)
        rt.startSynthetic(at("09:00"))
        rt.set(CoreIds.SCREEN, "OFF", "09:00")
        rt.set(CoreIds.SCREEN, "ON", "10:00")
        rt.set(CoreIds.SCREEN, "OFF", "10:00:08")
        assertThat(rt.signals()).isEmpty()
        assertThat(rt.lastSignal()).isNull()
        rt.set(CoreIds.SCREEN, "ON", "10:30")
        rt.set(CoreIds.SCREEN, "UNLOCKED", "10:30:05")
        assertThat(rt.signals()).containsExactly(at("10:30:05") to "SCREEN")
    }

    @Test
    fun `every source is in the contract's enum`() {
        val field = CoreCatalog.events.single { it.type == CoreIds.LIVENESS_SIGNAL }.fields.single { it.name == "source" }
        assertThat(field.enumValues).containsExactlyElementsIn(LivenessTracker.SOURCES)
    }
}
