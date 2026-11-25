package com.yusuaois.stillalive.core.pluginhost

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.common.time.VirtualClock
import com.yusuaois.stillalive.core.datahub.DataCatalog
import com.yusuaois.stillalive.core.datahub.DataHub
import com.yusuaois.stillalive.core.datahub.store.InMemoryStores
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.DailyWindow
import com.yusuaois.stillalive.core.model.data.ExportPolicy
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.Resolution
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.data.ValueType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.id.StreamId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.notify.ReminderEngine
import com.yusuaois.stillalive.core.notify.ReminderPolicySettings
import com.yusuaois.stillalive.core.pluginapi.AccessDeniedException
import com.yusuaois.stillalive.core.pluginapi.DataScope
import com.yusuaois.stillalive.core.pluginapi.ExportReader
import com.yusuaois.stillalive.core.pluginapi.NoExportReader
import com.yusuaois.stillalive.core.pluginapi.PluginContext
import com.yusuaois.stillalive.core.pluginapi.PluginFactory
import com.yusuaois.stillalive.core.pluginapi.PluginKind
import com.yusuaois.stillalive.core.pluginapi.PluginManifest
import com.yusuaois.stillalive.core.pluginapi.StillAlivePlugin
import com.yusuaois.stillalive.core.pluginapi.UserProfile
import com.yusuaois.stillalive.core.testing.FakeNotificationPresenter
import com.yusuaois.stillalive.core.testing.InstantWallTime
import com.yusuaois.stillalive.core.testing.ManualWallTime
import com.yusuaois.stillalive.core.testing.RecordingLogger
import com.yusuaois.stillalive.core.testing.TestDispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Guard of the export path: an exporter reaches nothing but bucketed aggregates of exportable metrics. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExportGuardTest {

    private val zone = ZoneId.of("Europe/Berlin")
    private fun t(time: String) = LocalDateTime.parse("2026-11-21T$time:00").atZone(zone).toInstant().toEpochMilli()

    private val shared = MetricId("core.activity.steps")
    private val personal = MetricId("core.secret_metric")

    private fun points(id: MetricId, export: ExportPolicy) = MetricDescriptor(
        id, LocalizedText.verbatim(id.value), LocalizedText.verbatim(id.value), Units.STEPS, ValueType.COUNTER, setOf(Aggregation.SUM), Aggregation.SUM,
        Resolution.PerEvent, MetricSource.Points, PluginId.CORE, export = export,
    )

    private inner class Harness(scope: TestScope) {
        val clock = VirtualClock(t("09:00"), zone)
        val hub = DataHub(clock, DataCatalog(), InMemoryStores(), { DailyWindow.parse("07:00", "23:00") }, InstantWallTime())
        val host: PluginHost
        private val engine = ReminderEngine(
            clock = clock, hub = hub, presenter = FakeNotificationPresenter(),
            settings = { ReminderPolicySettings(emptyList(), 0, 100, 0) }, categories = { null }, actionRouter = { _, _ -> error("none") },
            realm = "LIVE", idGenerator = { "r" },
        )

        init {
            hub.catalogRegistry.register(PluginId.CORE, metrics = listOf(points(shared, ExportPolicy.bucket("steps")), points(personal, ExportPolicy.None)))
            host = PluginHost(
                clock = clock, hub = hub, engine = engine,
                settingsStore = InMemorySettingsStore(), keyValues = InMemoryKeyValueStores(),
                dashboard = InMemoryDashboardStore(), enablement = InMemoryPluginEnablementStore(),
                capabilities = MutableStateFlow(Capability.entries.associateWith { CapabilityStatus.GRANTED }),
                profile = MutableStateFlow(UserProfile(DailyWindow.parse("07:00", "23:00"))),
                dispatchers = TestDispatchers(StandardTestDispatcher(scope.testScheduler)),
                wallTime = ManualWallTime(), logger = RecordingLogger(), sessionScope = scope.backgroundScope,
            )
        }
    }

    private fun manifest(id: String, kind: PluginKind, dataAccess: Set<String> = emptySet()) = PluginManifest(
        id = PluginId(id), displayName = LocalizedText.verbatim(id), version = "1", description = LocalizedText.verbatim(id), kind = kind,
        dataAccess = dataAccess.map(::DataScope).toSet(),
    )

    private class Capture(override val manifest: PluginManifest) : PluginFactory {
        var ctx: PluginContext? = null
        override fun create() = object : StillAlivePlugin {
            override val manifest = this@Capture.manifest
            override suspend fun start(ctx: PluginContext) { this@Capture.ctx = ctx }
        }
    }

    private suspend fun denied(block: suspend () -> Unit): Boolean = try {
        block()
        false
    } catch (e: AccessDeniedException) {
        true
    }

    @Test
    fun `an exporter reads only bucketed aggregates of exportable metrics`() = runTest {
        val h = Harness(this)
        val exporter = Capture(manifest("exp", PluginKind.EXPORTER))
        h.host.start(listOf(exporter))
        runCurrent()
        val ctx = exporter.ctx!!
        h.hub.pushPoint(MetricPoint(shared, t("08:10"), 40.0))
        h.hub.pushPoint(MetricPoint(shared, t("08:20"), 2.0))

        assertThat(ctx.export.metrics().map { it.key }).containsExactly("steps")
        assertThat(ctx.export.aggregate(shared, t("08:00"), t("08:15"))).isEqualTo(40.0)
        assertThat(denied { ctx.export.aggregate(personal, t("08:00"), t("08:15")) }).isTrue()
        assertThat(denied { ctx.export.aggregate(shared, t("08:00"), t("08:00") + 30_000) }).isTrue()
        assertThat(denied { ctx.export.aggregate(shared, t("08:00") + 1, t("08:15") + 1) }).isTrue()
        assertThat(denied { ctx.data.query(MetricQuery(shared, TimeRange.Today)) }).isTrue()
        assertThat(denied { ctx.data.state(StateId("core.activity.posture")) }).isTrue()
        assertThat(denied { ctx.data.events(EventFilter("hydration.intake"), TimeRange.Today) }).isTrue()
        assertThat(denied { ctx.data.stream(StreamId<Any>("core.sensor.acc")) }).isTrue()
        assertThat(ExportReader.MIN_BUCKET_MS).isEqualTo(60_000L)
    }

    @Test
    fun `other plugins get no export reader, exporters no data scopes`() = runTest {
        val h = Harness(this)
        val builtIn = Capture(manifest("plain", PluginKind.BUILT_IN, setOf("core.activity.*")))
        val greedy = Capture(manifest("greedy", PluginKind.EXPORTER, setOf("core.activity.*")))
        h.host.start(listOf(builtIn, greedy))
        runCurrent()
        assertThat(builtIn.ctx!!.export).isSameInstanceAs(NoExportReader)
        assertThat(denied { builtIn.ctx!!.export.aggregate(shared, t("08:00"), t("08:15")) }).isTrue()
        assertThat(h.host.status(PluginId("greedy"))?.state).isEqualTo(PluginState.FAILED)
        assertThat(h.host.status(PluginId("greedy"))?.error).contains("data scopes")
        assertThat(greedy.ctx).isNull()
    }

    @Test
    fun `a script cannot declare an exportable metric`() = runTest {
        val h = Harness(this)
        val script = Capture(manifest("user.s1", PluginKind.SCRIPT))
        h.host.start(listOf(script))
        runCurrent()
        val descriptor = MetricDescriptor(
            MetricId("user.s1.leak"), LocalizedText.verbatim("x"), LocalizedText.verbatim("x"), Units.COUNT, ValueType.COUNTER, setOf(Aggregation.SUM), Aggregation.SUM,
            Resolution.PerEvent, MetricSource.Points, PluginId("user.s1"), export = ExportPolicy.bucket("leak"),
        )
        assertThat(denied { script.ctx!!.metrics.define(descriptor) }).isTrue()
    }
}
