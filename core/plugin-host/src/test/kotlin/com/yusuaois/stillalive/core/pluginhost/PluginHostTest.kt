package com.yusuaois.stillalive.core.pluginhost

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.common.time.VirtualClock
import com.yusuaois.stillalive.core.datahub.DataCatalog
import com.yusuaois.stillalive.core.datahub.DataHub
import com.yusuaois.stillalive.core.datahub.store.InMemoryStores
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.model.data.DailyWindow
import com.yusuaois.stillalive.core.model.data.DndWindow
import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.notify.ReminderEngine
import com.yusuaois.stillalive.core.notify.ReminderPolicySettings
import com.yusuaois.stillalive.core.pluginapi.AccessDeniedException
import com.yusuaois.stillalive.core.pluginapi.ActionDescriptor
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginapi.DataScope
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.pluginapi.PluginContext
import com.yusuaois.stillalive.core.pluginapi.PluginFactory
import com.yusuaois.stillalive.core.pluginapi.PluginKind
import com.yusuaois.stillalive.core.pluginapi.PluginManifest
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import com.yusuaois.stillalive.core.pluginapi.ReminderContent
import com.yusuaois.stillalive.core.pluginapi.ReminderRequest
import com.yusuaois.stillalive.core.pluginapi.StillAlivePlugin
import com.yusuaois.stillalive.core.pluginapi.Trigger
import com.yusuaois.stillalive.core.pluginapi.UserProfile
import com.yusuaois.stillalive.core.testing.FakeNotificationPresenter
import com.yusuaois.stillalive.core.testing.InstantWallTime
import com.yusuaois.stillalive.core.testing.ManualWallTime
import com.yusuaois.stillalive.core.testing.RecordingLogger
import com.yusuaois.stillalive.core.testing.TestDispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class PluginHostTest {

    private val zone = ZoneId.of("Europe/Berlin")
    private fun t(time: String) = LocalDateTime.parse("2026-11-21T$time:00").atZone(zone).toInstant().toEpochMilli()

    private val allGranted = Capability.entries.associateWith { CapabilityStatus.GRANTED }

    private inner class Harness(val scope: TestScope, caps: Map<Capability, CapabilityStatus> = allGranted) {
        val clock = VirtualClock(t("09:00"), zone)
        val wall = ManualWallTime()
        val logger = RecordingLogger()
        val hub = DataHub(clock, DataCatalog(), InMemoryStores(), { DailyWindow.parse("07:00", "23:00") }, InstantWallTime())
        val presenter = FakeNotificationPresenter()
        val capabilities = MutableStateFlow(caps)
        val dashboard = InMemoryDashboardStore()
        private var ids = 0
        val host: PluginHost
        val engine = ReminderEngine(
            clock = clock, hub = hub, presenter = presenter,
            settings = { ReminderPolicySettings(listOf(DndWindow("Sleep", "22:00", "08:00")), minGapMs = 0, perCategoryPerHour = 100, mergeWindowMs = 0) },
            categories = { host.reminderCategory(it) },
            actionRouter = { p, a -> host.invokeAction(p, a) },
            realm = "REPLAY", idGenerator = { "r${++ids}" },
        )

        init {
            host = PluginHost(
                clock = clock, hub = hub, engine = engine,
                settingsStore = InMemorySettingsStore(), keyValues = InMemoryKeyValueStores(),
                dashboard = dashboard, enablement = InMemoryPluginEnablementStore(),
                capabilities = capabilities, profile = MutableStateFlow(UserProfile(DailyWindow.parse("07:00", "23:00"))),
                dispatchers = TestDispatchers(StandardTestDispatcher(scope.testScheduler)),
                wallTime = wall, logger = logger, sessionScope = scope.backgroundScope,
            )
            engine.start(scope.backgroundScope)
        }

        fun state(id: String) = host.status(PluginId(id))?.state

        fun advanceTo(time: String) {
            val target = t(time)
            while (clock.now() < target) {
                clock.advanceTo(minOf(target, clock.now() + 1_000))
                scope.runCurrent()
            }
            scope.runCurrent()
        }

        suspend fun events(type: String) = hub.events(EventFilter(type), TimeRange.Today, 10_000)
    }

    private fun manifest(
        id: String,
        dataAccess: Set<String> = emptySet(),
        events: List<String> = emptyList(),
        categories: List<String> = emptyList(),
        actions: List<String> = emptyList(),
        required: Set<Capability> = emptySet(),
        optional: Set<Capability> = emptySet(),
    ) = PluginManifest(
        id = PluginId(id), displayName = LocalizedText.verbatim(id), version = "1", description = LocalizedText.verbatim(id),
        kind = PluginKind.BUILT_IN, requiredCapabilities = required, optionalCapabilities = optional,
        dataAccess = dataAccess.map(::DataScope).toSet(),
        events = events.map { EventDescriptor(EventType(it), LocalizedText.verbatim(it), LocalizedText.verbatim(it), emptyList(), PluginId(id)) },
        reminderCategories = categories.map { ReminderCategory(it, LocalizedText.verbatim(it), LocalizedText.verbatim(it)) },
        actions = actions.map { ActionDescriptor(it, LocalizedText.verbatim(it)) },
    )

    /** A factory whose plugins run [body] in start(); counts instances and stops. */
    private class TestFactory(override val manifest: PluginManifest, val body: suspend (PluginContext) -> Unit) : PluginFactory {
        var created = 0
        var stopped = 0
        override fun create(): StillAlivePlugin {
            created++
            return object : StillAlivePlugin {
                override val manifest = this@TestFactory.manifest
                override suspend fun start(ctx: PluginContext) = body(ctx)
                override suspend fun stop() { stopped++ }
            }
        }
    }

    @Test
    fun `default widgets are added once, removed ones stay away, specs on the dashboard are refreshed in place`() = runTest {
        fun widget(id: String, span: Int = 1, page: String = WidgetSpec.HOME) = WidgetSpec(id = id, preset = "kpi", title = LocalizedText.verbatim(id), span = span, page = page)
        val v1 = manifest("plug").copy(defaultWidgets = listOf(widget("a"), widget("b")))
        val h = Harness(this)
        h.host.start(listOf(TestFactory(v1) {}))
        runCurrent()
        assertThat(h.dashboard.entries.value.map { it.spec.id }).containsExactly("a", "b").inOrder()
        h.dashboard.remove(PluginId("plug"), "b")
        val v2 = manifest("plug").copy(defaultWidgets = listOf(widget("a", span = 2, page = WidgetSpec.HYDRATION), widget("b"), widget("c")))
        h.host.install(TestFactory(v2) {})
        runCurrent()
        val entries = h.dashboard.entries.value
        assertThat(entries.map { it.spec.id }).containsExactly("a", "c").inOrder()
        assertThat(entries.first().spec.span).isEqualTo(2)
        assertThat(entries.first().spec.page).isEqualTo(WidgetSpec.HYDRATION)
        assertThat(entries.first().position).isEqualTo(0)
    }

    private fun reminder(key: String, category: String, at: Long) = ReminderRequest(
        key = key, category = category, trigger = Trigger.At(at),
        content = ReminderContent(LocalizedText.verbatim(key), LocalizedText.verbatim(key)),
    )

    @Test
    fun `a throwing plugin fails alone, its reminders are cancelled, the other plugin keeps running`() = runTest {
        val h = Harness(this)
        val good = TestFactory(manifest("good", events = listOf("good.tick"))) { ctx ->
            ctx.scope.launch { ctx.clock.ticks(1.minutes).collect { ctx.events.emit(EventType("good.tick"), at = it) } }
        }
        var crash = true
        val bad = TestFactory(manifest("bad", categories = listOf("bad.alert"))) { ctx ->
            ctx.reminders.schedule(reminder("later", "bad.alert", t("09:30")))
            ctx.scope.launch {
                ctx.clock.awaitUntil(t("09:10"))
                if (crash) error("boom")
            }
        }
        h.host.start(listOf(good, bad))
        runCurrent()
        assertThat(h.state("good")).isEqualTo(PluginState.RUNNING)
        assertThat(h.state("bad")).isEqualTo(PluginState.RUNNING)

        h.advanceTo("09:15")
        assertThat(h.state("bad")).isEqualTo(PluginState.FAILED)
        assertThat(h.host.status(PluginId("bad"))!!.error).contains("boom")
        assertThat(h.events("core.reminder.cancelled").single().payload.getValue("pluginId").jsonPrimitive.content).isEqualTo("bad")
        assertThat(h.engine.active.value).isEmpty()
        assertThat(h.state("good")).isEqualTo(PluginState.RUNNING)
        val ticksAtFailure = h.events("good.tick").size

        h.advanceTo("09:30")
        assertThat(h.events("good.tick").size).isEqualTo(ticksAtFailure + 15)
        assertThat(h.presenter.shown).isEmpty()
        val transitions = h.events("core.plugin.state_changed").map { it.payload.getValue("pluginId").jsonPrimitive.content to it.payload.getValue("to").jsonPrimitive.content }
        assertThat(transitions).contains("bad" to "FAILED")
        assertThat(h.logger.lines.any { it.startsWith("E/plugin-host: bad failed") }).isTrue()

        crash = false
        h.host.restart(PluginId("bad"))
        runCurrent()
        assertThat(h.state("bad")).isEqualTo(PluginState.RUNNING)
        assertThat(bad.created).isEqualTo(2)
    }

    @Test
    fun `writes outside the namespace and reads outside the data scopes are rejected`() = runTest {
        val h = Harness(this)
        val results = mutableMapOf<String, String>()
        suspend fun attempt(name: String, block: suspend () -> Unit) {
            results[name] = try { block(); "ok" } catch (e: AccessDeniedException) { "denied" }
        }
        val snoop = TestFactory(manifest("snoop", dataAccess = setOf("core.activity.*"), events = listOf("snoop.seen"), categories = listOf("snoop.note"), actions = listOf("poke"))) { ctx ->
            attempt("emit own") { ctx.events.emit(EventType("snoop.seen")) }
            attempt("emit undeclared") { ctx.events.emit(EventType("snoop.other")) }
            attempt("emit core") { ctx.events.emit(EventType("core.fake")) }
            attempt("state other plugin") { ctx.states.set(StateId("sedentary.bout"), "SITTING", ctx.clock.now()) }
            attempt("push undeclared metric") { ctx.metrics.push(MetricId("snoop.count"), 1.0) }
            attempt("push other metric") { ctx.metrics.push(MetricId("hydration.intake_today"), 1.0) }
            attempt("read posture") { ctx.data.posture() }
            attempt("read screen") { ctx.data.state(StateId("core.device.screen")) }
            attempt("read other events") { ctx.data.events(EventFilter("hydration.intake"), TimeRange.Today, 10) }
            attempt("read own events") { ctx.data.events(EventFilter("snoop.seen"), TimeRange.Today, 10) }
            attempt("remind other category") { ctx.reminders.schedule(reminder("x", "hydration.drink", t("10:00"))) }
            attempt("remind own category") { ctx.reminders.schedule(reminder("x", "snoop.note", t("10:00"))) }
            ctx.actions.handle("poke") { ActionResult.Done }
        }
        h.host.start(listOf(snoop))
        runCurrent()

        assertThat(results).containsExactly(
            "emit own", "ok", "emit undeclared", "denied", "emit core", "denied", "state other plugin", "denied",
            "push undeclared metric", "denied", "push other metric", "denied", "read posture", "ok", "read screen", "denied",
            "read other events", "denied", "read own events", "ok", "remind other category", "denied", "remind own category", "ok",
        )
        assertThat(h.state("snoop")).isEqualTo(PluginState.RUNNING)
        assertThat(h.host.invokeAction(PluginId("snoop"), PluginAction("poke", origin = ActionOrigin.WIDGET))).isEqualTo(ActionResult.Done)
        assertThat(h.host.invokeAction(PluginId("snoop"), PluginAction("nope", origin = ActionOrigin.WIDGET))).isInstanceOf(ActionResult.Failed::class.java)
    }

    @Test
    fun `an undeclared action handler or a manifest outside the namespace fails the plugin`() = runTest {
        val h = Harness(this)
        val sneaky = TestFactory(manifest("sneaky")) { ctx -> ctx.actions.handle("undeclared") { ActionResult.Done } }
        val foreign = TestFactory(manifest("foreign", events = emptyList(), categories = listOf("other.alert"))) { }
        h.host.start(listOf(sneaky, foreign))
        runCurrent()
        assertThat(h.state("sneaky")).isEqualTo(PluginState.FAILED)
        assertThat(h.state("foreign")).isEqualTo(PluginState.FAILED)
        assertThat(h.host.status(PluginId("foreign"))!!.error).contains("outside the namespace")
        assertThat(foreign.created).isEqualTo(0)
    }

    @Test
    fun `NEEDS_PERMISSION and DEGRADED follow capability changes`() = runTest {
        val h = Harness(this, allGranted + (Capability.ACTIVITY_RECOGNITION to CapabilityStatus.DENIED) + (Capability.NOTIFICATIONS to CapabilityStatus.DENIED))
        val needy = TestFactory(manifest("needy", required = setOf(Capability.ACTIVITY_RECOGNITION), optional = setOf(Capability.NOTIFICATIONS))) { }
        h.host.start(listOf(needy))
        runCurrent()
        assertThat(h.state("needy")).isEqualTo(PluginState.NEEDS_PERMISSION)
        assertThat(h.host.status(PluginId("needy"))!!.missingRequired).containsExactly(Capability.ACTIVITY_RECOGNITION)
        assertThat(needy.created).isEqualTo(0)

        h.capabilities.value = h.capabilities.value + (Capability.ACTIVITY_RECOGNITION to CapabilityStatus.GRANTED)
        runCurrent()
        assertThat(h.state("needy")).isEqualTo(PluginState.DEGRADED)
        assertThat(h.host.status(PluginId("needy"))!!.missingOptional).containsExactly(Capability.NOTIFICATIONS)

        h.capabilities.value = h.capabilities.value + (Capability.NOTIFICATIONS to CapabilityStatus.GRANTED)
        runCurrent()
        assertThat(h.state("needy")).isEqualTo(PluginState.RUNNING)
        assertThat(needy.created).isEqualTo(2)

        h.capabilities.value = h.capabilities.value + (Capability.ACTIVITY_RECOGNITION to CapabilityStatus.PERMANENTLY_DENIED)
        runCurrent()
        assertThat(h.state("needy")).isEqualTo(PluginState.NEEDS_PERMISSION)
        assertThat(needy.stopped).isEqualTo(2)

        h.host.setEnabled(PluginId("needy"), false)
        assertThat(h.state("needy")).isEqualTo(PluginState.DISABLED)
        val path = h.events("core.plugin.state_changed").map { it.payload.getValue("to").jsonPrimitive.content }
        assertThat(path).containsExactly("NEEDS_PERMISSION", "STARTING", "DEGRADED", "STOPPED", "STARTING", "RUNNING", "NEEDS_PERMISSION", "DISABLED").inOrder()
    }

    @Test
    fun `the start watchdog fails a plugin whose start does not return`() = runTest {
        val h = Harness(this)
        val slow = TestFactory(manifest("slow")) { awaitCancellation() }
        val fine = TestFactory(manifest("fine")) { }
        val starting = launch { h.host.start(listOf(slow, fine)) }
        runCurrent()
        assertThat(h.state("slow")).isEqualTo(PluginState.STARTING)
        h.wall.advanceBy(4.seconds)
        runCurrent()
        assertThat(h.state("slow")).isEqualTo(PluginState.STARTING)
        h.wall.advanceBy(1.seconds)
        runCurrent()
        assertThat(h.state("slow")).isEqualTo(PluginState.FAILED)
        assertThat(h.host.status(PluginId("slow"))!!.error).contains("did not return")
        assertThat(h.state("fine")).isEqualTo(PluginState.RUNNING)
        assertThat(starting.isCompleted).isTrue()
    }
}
