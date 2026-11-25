package com.yusuaois.stillalive.core.pluginhost

import com.yusuaois.stillalive.core.common.AppDispatchers
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.datahub.DataHub
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.model.capability.isUsable
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.id.DataIds
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.notify.ReminderEngine
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.pluginapi.PluginFactory
import com.yusuaois.stillalive.core.pluginapi.ContactChannel
import com.yusuaois.stillalive.core.pluginapi.ExportReader
import com.yusuaois.stillalive.core.pluginapi.NoContactChannel
import com.yusuaois.stillalive.core.pluginapi.NoExportReader
import com.yusuaois.stillalive.core.pluginapi.PluginKind
import com.yusuaois.stillalive.core.pluginapi.SessionRealm
import com.yusuaois.stillalive.core.pluginapi.PluginManifest
import com.yusuaois.stillalive.core.pluginapi.PluginSettings
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import com.yusuaois.stillalive.core.pluginapi.SettingsValues
import com.yusuaois.stillalive.core.pluginapi.StillAlivePlugin
import com.yusuaois.stillalive.core.pluginapi.UserProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

enum class PluginState { DISABLED, NEEDS_PERMISSION, STARTING, RUNNING, DEGRADED, FAILED, STOPPED }

data class PluginStatus(
    val manifest: PluginManifest,
    val state: PluginState,
    val error: String? = null,
    val missingRequired: Set<Capability> = emptySet(),
    val missingOptional: Set<Capability> = emptySet(),
)

/**
 * Validates, starts and isolates the plugins of one session, each on its own serial dispatcher under a SupervisorJob.
 * An uncaught exception or a start longer than [startTimeout] (wall time) marks a plugin FAILED and cancels its scope
 * and reminders; the other plugins keep running.
 */
class PluginHost(
    private val clock: Clock,
    private val hub: DataHub,
    private val engine: ReminderEngine,
    private val settingsStore: SettingsStore,
    private val keyValues: KeyValueStoreFactory,
    private val dashboard: DashboardStore,
    private val enablement: PluginEnablementStore,
    private val capabilities: StateFlow<Map<Capability, CapabilityStatus>>,
    private val profile: StateFlow<UserProfile>,
    private val dispatchers: AppDispatchers,
    private val wallTime: WallTimeSource,
    private val logger: Logger,
    private val sessionScope: CoroutineScope,
    private val startTimeout: Duration = 5.seconds,
    private val realm: SessionRealm = SessionRealm.LIVE,
    private val contacts: ContactChannel = NoContactChannel,
    private val randomSeed: Long? = null,
) {
    private class Running(val plugin: StillAlivePlugin, val scope: CoroutineScope, val dispatcher: CoroutineDispatcher)

    private sealed interface StartResult {
        data object Started : StartResult
        data object TimedOut : StartResult
        data class Threw(val error: Throwable) : StartResult
        data object Cancelled : StartResult
    }

    private val lifecycle = Mutex()

    private val mutex = Mutex()
    private val factories = LinkedHashMap<PluginId, PluginFactory>()
    private val running = HashMap<PluginId, Running>()
    private val handlers = ConcurrentHashMap<Pair<PluginId, String>, suspend (PluginAction) -> ActionResult>()
    private val statuses = MutableStateFlow<Map<PluginId, PluginStatus>>(emptyMap())

    val plugins: StateFlow<List<PluginStatus>> = statuses.map { it.values.toList() }
        .stateIn(sessionScope, SharingStarted.Eagerly, emptyList())

    fun status(id: PluginId): PluginStatus? = statuses.value[id]

    val currentStatuses: List<PluginStatus> get() = statuses.value.values.toList()

    /** The export view of this session's data, as an exporter plugin sees it (used for the export preview). */
    fun exportReader(): ExportReader = HubExportReader(hub)

    /** Category lookup for the ReminderEngine. */
    fun reminderCategory(id: String): ReminderCategory? = categories.firstOrNull { it.id == id }

    val categories: List<ReminderCategory>
        get() = synchronized(factories) { factories.values.flatMap { it.manifest.reminderCategories } }

    /** Registers all plugins, starts the enabled ones and keeps reacting to capability changes. */
    suspend fun start(all: List<PluginFactory>) {
        lifecycle.withLock {
            for (factory in all) {
                val manifest = factory.manifest
                val problem = validate(manifest)
                synchronized(factories) { factories[manifest.id] = factory }
                if (problem != null) {
                    setStatus(PluginStatus(manifest, PluginState.FAILED, problem))
                    continue
                }
                hub.catalogRegistry.register(manifest.id, manifest.metrics, manifest.states, manifest.events, manifest.streams)
                seedWidgets(manifest)
            }
            for (factory in all) evaluate(factory.manifest.id, restart = false)
        }
        sessionScope.launch {
            capabilities.collect {
                lifecycle.withLock { synchronized(factories) { factories.keys.toList() }.forEach { id -> evaluate(id, restart = false) } }
            }
        }
    }

    /**
     * Adds a plugin while the session runs, or replaces the one with the same ID (scripts): stops the old instance,
     * re-registers its data items and starts the new one if enabled, also when the previous version had FAILED.
     */
    suspend fun install(factory: PluginFactory) = lifecycle.withLock {
        val manifest = factory.manifest
        val id = manifest.id
        if (mutex.withLock { id in running }) stopPlugin(id, PluginState.STOPPED)
        hub.catalogRegistry.unregister(id)
        synchronized(factories) { factories[id] = factory }
        val problem = validate(manifest)
        if (problem != null) {
            setStatus(PluginStatus(manifest, PluginState.FAILED, problem))
            return@withLock
        }
        hub.catalogRegistry.register(id, manifest.metrics, manifest.states, manifest.events, manifest.streams)
        seedWidgets(manifest)
        evaluate(id, restart = true)
    }

    /** Stops and forgets a plugin that no longer exists (a deleted script); its data stay in the store. */
    suspend fun uninstall(id: PluginId) = lifecycle.withLock {
        stopPlugin(id, PluginState.STOPPED)
        hub.catalogRegistry.unregister(id)
        synchronized(factories) { factories.remove(id) }
        statuses.update { it - id }
    }

    suspend fun stopAll() = lifecycle.withLock {
        val ids = mutex.withLock { running.keys.toList() }
        ids.forEach { stopPlugin(it, PluginState.STOPPED) }
    }

    suspend fun setEnabled(id: PluginId, enabled: Boolean) = lifecycle.withLock {
        enablement.set(id, enabled)
        if (enabled) evaluate(id, restart = true) else stopPlugin(id, PluginState.DISABLED)
    }

    /** The user restarts a FAILED (or any) plugin. */
    suspend fun restart(id: PluginId) = lifecycle.withLock {
        stopPlugin(id, PluginState.STOPPED)
        evaluate(id, restart = true)
    }

    /** Routes a widget or notification action to the owning plugin's handler, on the plugin's dispatcher. */
    suspend fun invokeAction(plugin: PluginId, action: PluginAction): ActionResult {
        val handler = handlers[plugin to action.name] ?: return ActionResult.Failed("${plugin.value} has no action ${action.name}")
        val target = mutex.withLock { running[plugin] } ?: return ActionResult.Failed("${plugin.value} is not running")
        return try {
            coroutineScope { async(target.scope.coroutineContext) { handler(action) }.await() }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            ActionResult.Failed("${plugin.value} was stopped")
        } catch (e: Exception) {
            fail(plugin, "action ${action.name} failed: $e")
            ActionResult.Failed(e.toString())
        }
    }

    private suspend fun evaluate(id: PluginId, restart: Boolean) {
        val factory = synchronized(factories) { factories[id] } ?: return
        val manifest = factory.manifest
        val current = statuses.value[id]
        if (current?.state == PluginState.FAILED && !restart) return
        if (enablement.enabled.value[id] == false) {
            if (current?.state != PluginState.DISABLED) setStatus(PluginStatus(manifest, PluginState.DISABLED))
            return
        }
        val caps = capabilities.value
        val missingRequired = manifest.requiredCapabilities.filterNot { caps[it]?.isUsable == true }.toSet()
        val missingOptional = manifest.optionalCapabilities.filterNot { caps[it]?.isUsable == true }.toSet()
        val isRunning = mutex.withLock { id in running }
        when {
            missingRequired.isNotEmpty() -> {
                if (isRunning) stopPlugin(id, PluginState.NEEDS_PERMISSION)
                val next = PluginStatus(manifest, PluginState.NEEDS_PERMISSION, null, missingRequired, missingOptional)
                if (statuses.value[id] != next) setStatus(next)
            }
            !isRunning -> startPlugin(factory, missingOptional)
            current != null && current.missingOptional != missingOptional -> {
                stopPlugin(id, PluginState.STOPPED)
                startPlugin(factory, missingOptional)
            }
        }
    }

    private suspend fun startPlugin(factory: PluginFactory, missingOptional: Set<Capability>) {
        val manifest = factory.manifest
        val id = manifest.id
        setStatus(PluginStatus(manifest, PluginState.STARTING, missingOptional = missingOptional))
        val plugin = try {
            factory.create()
        } catch (e: Exception) {
            fail(id, "create failed: $e")
            return
        }
        val dispatcher = dispatchers.serial("plugin-${id.value}")
        val handler = CoroutineExceptionHandler { _, e -> sessionScope.launch { fail(id, e.toString()) } }
        val scope = CoroutineScope(SupervisorJob(sessionScope.coroutineContext[Job]) + dispatcher + handler)
        val context = GuardedContext(
            manifest = manifest, clock = clock, scope = scope, hub = hub, engine = engine,
            settings = settingsFor(manifest, scope), storage = keyValues.forPlugin(id), profile = profile,
            capabilities = capabilities, dashboard = dashboard,
            registerAction = { name, h ->
                require(manifest.kind == PluginKind.SCRIPT || manifest.actions.any { it.name == name }) { "Action $name is not declared in the manifest" }
                handlers[id to name] = h
            },
            logger = logger,
            realm = realm,
            export = if (manifest.kind == PluginKind.EXPORTER) HubExportReader(hub) else NoExportReader,
            contacts = if (Capability.SEND_ALERTS in manifest.requiredCapabilities + manifest.optionalCapabilities) {
                GuardedContacts(contacts, capabilities)
            } else NoContactChannel,
            random = randomSeed?.let { kotlin.random.Random(it * 31 + id.value.hashCode()) } ?: kotlin.random.Random.Default,
        )
        mutex.withLock { running[id] = Running(plugin, scope, dispatcher) }

        when (val result = runStart(plugin, context, scope)) {
            StartResult.Started -> {
                if (statuses.value[id]?.state == PluginState.FAILED) return
                setStatus(PluginStatus(manifest, if (missingOptional.isEmpty()) PluginState.RUNNING else PluginState.DEGRADED, missingOptional = missingOptional))
            }
            StartResult.TimedOut -> fail(id, "start did not return within $startTimeout")
            is StartResult.Threw -> fail(id, "start failed: ${result.error}")
            StartResult.Cancelled -> if (statuses.value[id]?.state != PluginState.FAILED) fail(id, "start was cancelled")
        }
    }

    /** `plugin.start(ctx)` on the plugin's dispatcher, raced against the wall-time watchdog. */
    private suspend fun runStart(plugin: StillAlivePlugin, context: GuardedContext, scope: CoroutineScope): StartResult = try {
        coroutineScope {
            val start = async(scope.coroutineContext) { plugin.start(context) }
            val watchdog = async { wallTime.sleep(startTimeout) }
            val result = select {
                start.onAwait { StartResult.Started }
                watchdog.onAwait { StartResult.TimedOut }
            }
            watchdog.cancel()
            if (result == StartResult.TimedOut) start.cancel()
            result
        }
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        StartResult.Cancelled
    } catch (e: Exception) {
        StartResult.Threw(e)
    }

    private suspend fun stopPlugin(id: PluginId, newState: PluginState) {
        val target = mutex.withLock { running.remove(id) }
        if (target != null) {
            try {
                withContext(target.dispatcher) { target.plugin.stop() }
            } catch (e: Exception) {
                if (e is CancellationException) currentCoroutineContext().ensureActive()
                logger.warn(TAG, "${id.value}: stop() threw", e)
            }
            target.scope.cancel()
            handlers.keys.removeAll { it.first == id }
            engine.cancelAll(id)
        }
        statuses.value[id]?.let { if (it.state != newState) setStatus(it.copy(state = newState, error = null)) }
    }

    /** Marks [id] FAILED; safe to call from anywhere (never takes the lifecycle lock). */
    private suspend fun fail(id: PluginId, message: String) {
        logger.error(TAG, "${id.value} failed: $message")
        val target = mutex.withLock { running.remove(id) }
        target?.scope?.cancel()
        handlers.keys.removeAll { it.first == id }
        if (currentCoroutineContext().isActive) engine.cancelAll(id)
        val manifest = synchronized(factories) { factories[id]?.manifest } ?: return
        setStatus(PluginStatus(manifest, PluginState.FAILED, message))
    }

    private suspend fun setStatus(status: PluginStatus) {
        val previous = statuses.value[status.manifest.id]
        statuses.update { it + (status.manifest.id to status) }
        if (previous?.state != status.state) {
            hub.appendEvent(
                Event(
                    type = EventType("core.plugin.state_changed"), at = clock.now(), source = PluginId.CORE,
                    payload = buildJsonObject {
                        put("pluginId", status.manifest.id.value)
                        put("from", previous?.state?.name ?: "NONE")
                        put("to", status.state.name)
                        status.error?.let { put("error", it) }
                    },
                ),
            )
        }
    }

    private fun settingsFor(manifest: PluginManifest, scope: CoroutineScope): PluginSettings {
        val values = settingsStore.observe(manifest.id)
            .map { stored -> SettingsValues(manifest.settings, stored.mapNotNull { (k, v) -> manifest.settings.field(k)?.validate(v)?.let { k to it } }.toMap()) }
            .stateIn(scope, SharingStarted.Eagerly, SettingsValues(manifest.settings, emptyMap()))
        return object : PluginSettings {
            override val values = values
        }
    }

    /**
     * Adds each default widget once (also one a newer plugin version brings), never again after the user removed it.
     * A default widget still on the dashboard gets the current spec in place, so corrections reach installed apps.
     */
    private suspend fun seedWidgets(manifest: PluginManifest) {
        manifest.defaultWidgets.forEach { spec ->
            when {
                dashboard.markSeeded(manifest.id, spec.id) -> dashboard.upsert(manifest.id, spec)
                dashboard.entries.value.any { it.owner == manifest.id && it.spec.id == spec.id && it.spec != spec } -> dashboard.upsert(manifest.id, spec)
            }
        }
    }

    /** Returns a problem description, or null if the manifest is consistent. */
    private fun validate(m: PluginManifest): String? {
        val ns = m.id.value
        if (m.kind != PluginKind.SYSTEM && ns in DataIds.RESERVED_PLUGIN_IDS) return "reserved plugin id $ns"
        val ids = m.metrics.map { it.id.value } + m.states.map { it.id.value } + m.events.map { it.type.value } +
            m.streams.map { it.id } + m.reminderCategories.map { it.id }
        ids.firstOrNull { !DataIds.belongsTo(it, ns) }?.let { return "$it is outside the namespace $ns" }
        (m.metrics.map { it.owner } + m.states.map { it.owner } + m.events.map { it.owner } + m.streams.map { it.owner })
            .firstOrNull { it != m.id }?.let { return "a descriptor declares the owner ${it.value}" }
        m.defaultWidgets.groupBy { it.id }.filterValues { it.size > 1 }.keys.firstOrNull()?.let { return "duplicate widget id $it" }
        if (m.kind == PluginKind.EXPORTER && m.dataAccess.isNotEmpty()) return "an exporter may not declare data scopes"
        if (m.kind == PluginKind.EXPORTER && m.metrics.any { it.export.allowed }) return "an exporter may not declare exportable metrics"
        return null
    }

    private companion object {
        const val TAG = "plugin-host"
    }
}
