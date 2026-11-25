package com.yusuaois.stillalive.feature.export

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** The exporter on the virtual clock, with a fake MQTT connection. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExportPluginTest {

    private class FakeTransport : ExportTransport {
        override val connected = MutableStateFlow(true)
        val published = mutableListOf<Pair<String, String>>()
        var broker: BrokerConfig? = null
        var connects = 0

        override suspend fun connect(config: BrokerConfig) {
            broker = config
            connects++
        }

        override suspend fun publish(topic: String, payload: String): Boolean {
            if (!connected.value) return false
            published += topic to payload
            return true
        }

        override suspend fun disconnect() = Unit

        fun telemetry(): List<JsonObject> = published.filter { it.first == ExportIds.TELEMETRY_TOPIC }
            .flatMap { Json.parseToJsonElement(it.second).jsonArray.map { e -> e.jsonObject } }

        fun attributes(): List<JsonObject> = published.filter { it.first == ExportIds.ATTRIBUTES_TOPIC }.map { Json.parseToJsonElement(it.second).jsonObject }
    }

    private val steps = MetricId("core.activity.steps")
    private fun at(time: String) = TestRuntime.at("2026-11-21T$time")

    private suspend fun TestScope.runtime(transport: FakeTransport, enabled: Boolean = true): TestRuntime {
        val rt = TestRuntime(this, plugins = listOf(ExportPluginFactory(transport = { transport }, appVersion = "test")))
        rt.settings.set(ExportManifest.ID, ExportSettings.ACCESS_TOKEN, JsonPrimitive("live-token"))
        rt.settings.set(ExportManifest.ID, ExportSettings.DEMO_ACCESS_TOKEN, JsonPrimitive("demo-token"))
        rt.settings.set(ExportManifest.ID, ExportSettings.DEPARTMENT, JsonPrimitive("Office"))
        if (enabled) rt.settings.set(ExportManifest.ID, ExportSettings.ENABLED, JsonPrimitive(true))
        return rt
    }

    private suspend fun TestRuntime.steps(at: Long, n: Int) = session.hub.pushPoint(MetricPoint(steps, at, n.toDouble()))
    private suspend fun TestRuntime.backlog() = session.hub.query(MetricQuery(ExportIds.BACKLOG, TimeRange.Last(30.days), agg = Aggregation.LAST)).value
    private suspend fun TestRuntime.state() = session.hub.state(ExportIds.STATUS).value.value

    @Test
    fun `off by default - nothing is sent, no connection`() = runTest {
        val transport = FakeTransport()
        val rt = runtime(transport, enabled = false)
        rt.startSynthetic(at("08:00"))
        rt.steps(at("08:01"), 120)
        rt.advanceBy(1.hours, step = 1.minutes)
        assertThat(transport.connects).isEqualTo(0)
        assertThat(transport.published).isEmpty()
        assertThat(rt.state()).isEqualTo("OFF")
    }

    @Test
    fun `one message after each closed bucket - aggregates only, attributes without a name`() = runTest {
        val transport = FakeTransport()
        val rt = runtime(transport)
        rt.startLive()
        rt.steps(at("08:03"), 100)
        rt.steps(at("08:14"), 50)
        rt.steps(at("08:16"), 7)
        rt.advanceTo(at("08:15"), step = 30.kotlinSeconds())
        val first = transport.telemetry().single()
        assertThat(first.getValue("ts").jsonPrimitive.long).isEqualTo(at("08:00"))
        val values = first.getValue("values").jsonObject
        assertThat(values.getValue("steps").jsonPrimitive.long).isEqualTo(150)
        assertThat(values.getValue("bucketMin").jsonPrimitive.long).isEqualTo(15)
        assertThat(values.keys).containsExactly("bucketMin", "steps")
        assertThat(transport.broker).isEqualTo(BrokerConfig("10.0.2.2", 1883, "live-token"))
        val attributes = transport.attributes().single()
        assertThat(attributes.keys).containsExactly("department", "bucketMin", "schema", "realm", "client")
        assertThat(attributes.getValue("department").jsonPrimitive.content).isEqualTo("Office")
        assertThat(rt.state()).isEqualTo("CONNECTED")

        rt.advanceTo(at("08:30"), step = 30.kotlinSeconds())
        assertThat(transport.telemetry().map { it.getValue("ts").jsonPrimitive.long }).containsExactly(at("08:00"), at("08:15")).inOrder()
        assertThat(transport.telemetry()[1].getValue("values").jsonObject.getValue("steps").jsonPrimitive.long).isEqualTo(7)
        assertThat(rt.events("export.batch_sent")).hasSize(2)
    }

    @Test
    fun `offline - buckets wait and are sent in order once connected`() = runTest {
        val transport = FakeTransport()
        transport.connected.value = false
        val rt = runtime(transport)
        rt.startLive()
        rt.steps(at("08:20"), 30)
        rt.advanceTo(at("09:01"), step = 1.minutes)
        assertThat(transport.published).isEmpty()
        assertThat(rt.state()).isEqualTo("CONNECTING")
        assertThat(rt.backlog()).isEqualTo(4.0)

        transport.connected.value = true
        rt.advanceBy(1.minutes)
        val ts = transport.telemetry().map { it.getValue("ts").jsonPrimitive.long }
        assertThat(ts).containsExactly(at("08:00"), at("08:15"), at("08:30"), at("08:45")).inOrder()
        assertThat(transport.published.count { it.first == ExportIds.TELEMETRY_TOPIC }).isEqualTo(1)
        assertThat(rt.backlog()).isEqualTo(0.0)
    }

    @Test
    fun `switching off stops sending and clears the queue`() = runTest {
        val transport = FakeTransport()
        transport.connected.value = false
        val rt = runtime(transport)
        rt.startLive()
        rt.advanceTo(at("09:00"), step = 1.minutes)
        rt.settings.set(ExportManifest.ID, ExportSettings.ENABLED, JsonPrimitive(false))
        rt.advanceBy(1.minutes)
        assertThat(rt.state()).isEqualTo("OFF")
        assertThat(rt.backlog()).isEqualTo(0.0)

        transport.connected.value = true
        rt.advanceTo(at("10:00"), step = 1.minutes)
        assertThat(transport.published).isEmpty()

        rt.settings.set(ExportManifest.ID, ExportSettings.ENABLED, JsonPrimitive(true))
        rt.advanceTo(at("10:16"), step = 1.minutes)
        assertThat(transport.telemetry().map { it.getValue("ts").jsonPrimitive.long }).containsExactly(at("10:00"))
    }

    @Test
    fun `replay data carry virtual time and go to the demo device`() = runTest {
        val transport = FakeTransport()
        val rt = runtime(transport)
        rt.settings.set(ExportManifest.ID, ExportSettings.BUCKET, JsonPrimitive("1"))
        rt.startSynthetic(at("14:00"))
        rt.advanceTo(at("14:03"), step = 10.kotlinSeconds())
        assertThat(transport.broker?.token).isEqualTo("demo-token")
        assertThat(transport.telemetry().map { it.getValue("ts").jsonPrimitive.long }).containsExactly(at("14:00"), at("14:01"), at("14:02")).inOrder()
        assertThat(transport.attributes().single().getValue("realm").jsonPrimitive.content).isEqualTo("REPLAY")
    }

    @Test
    fun `without token or department nothing is sent`() = runTest {
        val transport = FakeTransport()
        val rt = runtime(transport)
        rt.settings.set(ExportManifest.ID, ExportSettings.DEPARTMENT, JsonPrimitive(""))
        rt.startLive()
        rt.advanceTo(at("08:30"), step = 1.minutes)
        assertThat(rt.state()).isEqualTo("NOT_SET_UP")
        assertThat(transport.connects).isEqualTo(0)
    }

    @Test
    fun `the queue keeps at most 7 days`() = runTest {
        val transport = FakeTransport()
        transport.connected.value = false
        val rt = runtime(transport)
        rt.settings.set(ExportManifest.ID, ExportSettings.BUCKET, JsonPrimitive("60"))
        rt.startLive()
        rt.advanceBy(9.days, step = 30.minutes)
        assertThat(rt.backlog()).isEqualTo(7.0 * 24)
        transport.connected.value = true
        rt.advanceBy(1.minutes)
        val ts = transport.telemetry().map { it.getValue("ts").jsonPrimitive.long }
        assertThat(ts).hasSize(7 * 24)
        assertThat(ts).isInOrder()
        assertThat(ts.first()).isAtLeast(rt.clock.now() - 7.days.inWholeMilliseconds - 3_600_000)
    }

    @Test
    fun `a full queue of 1-minute buckets moves on bucket by bucket`() = runTest {
        val transport = FakeTransport()
        transport.connected.value = false
        val rt = runtime(transport)
        rt.settings.set(ExportManifest.ID, ExportSettings.BUCKET, JsonPrimitive("1"))
        rt.startLive()
        rt.advanceBy(8.days, step = 10.minutes)
        assertThat(rt.backlog()).isEqualTo(7.0 * 24 * 60)
        transport.connected.value = true
        rt.advanceBy(1.minutes)
        val ts = transport.telemetry().map { it.getValue("ts").jsonPrimitive.long }
        assertThat(ts.size).isAtLeast(7 * 24 * 60)
        assertThat(ts.zipWithNext().all { (a, b) -> b - a == 60_000L }).isTrue()
    }

    private fun Int.kotlinSeconds() = kotlin.time.Duration.parse("${this}s")

    @Suppress("unused")
    private fun JsonArray.timestamps() = map { it.jsonObject.getValue("ts").jsonPrimitive.long }
}
