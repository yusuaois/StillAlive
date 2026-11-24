package com.yusuaois.stillalive.core.pluginapi

import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.model.data.DailyWindow
import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.data.StreamDescriptor
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** A StillAlive service. Built-in plugins and user scripts implement the same SPI. */
interface StillAlivePlugin {
    val manifest: PluginManifest

    /** Called once per session. Launch long-running work in `ctx.scope` and return quickly (watchdog: 5 s). */
    suspend fun start(ctx: PluginContext)

    /** Called before the plugin's scope is cancelled. */
    suspend fun stop() {}
}

/**
 * Contributed to a Hilt multibinding `Set<PluginFactory>`; the host creates a fresh instance per session so that no
 * state leaks from a replay into the live realm.
 */
interface PluginFactory {
    val manifest: PluginManifest
    fun create(): StillAlivePlugin
}

/**
 * SYSTEM: the core's own descriptors. BUILT_IN: a plugin module of the app. SCRIPT: a user script. EXPORTER: a plugin
 * that sends aggregates off the device — it reads only through [ExportReader].
 */
enum class PluginKind { SYSTEM, BUILT_IN, SCRIPT, EXPORTER }

/** Read access pattern: an exact ID or a prefix ending in `.*` (e.g. `core.activity.*`). */
@JvmInline
value class DataScope(val pattern: String) {
    fun matches(id: String): Boolean =
        if (pattern.endsWith(".*")) id.startsWith(pattern.removeSuffix("*")) else id == pattern
}

/** An action a plugin offers to widget buttons and notification buttons. */
data class ActionDescriptor(val name: String, val label: LocalizedText)

/** Static description of a plugin: identity, capabilities, data scopes, catalog entries, widgets, settings, actions. */
data class PluginManifest(
    val id: PluginId,
    val displayName: LocalizedText,
    val version: String,
    val description: LocalizedText,
    val kind: PluginKind,
    val requiredCapabilities: Set<Capability> = emptySet(),
    val optionalCapabilities: Set<Capability> = emptySet(),
    val dataAccess: Set<DataScope> = emptySet(),
    val metrics: List<MetricDescriptor> = emptyList(),
    val states: List<StateDescriptor> = emptyList(),
    val events: List<EventDescriptor> = emptyList(),
    val streams: List<StreamDescriptor> = emptyList(),
    val defaultWidgets: List<WidgetSpec> = emptyList(),
    val settings: SettingsSchema = SettingsSchema(),
    val reminderCategories: List<ReminderCategory> = emptyList(),
    val actions: List<ActionDescriptor> = emptyList(),
)

/** Where an action comes from. DEBUG exists only in debug builds; plugins accept test actions only from there. */
enum class ActionOrigin { WIDGET, NOTIFICATION, SCRIPT, SIMULATED, DEBUG }

data class PluginAction(
    val name: String,
    val args: JsonObject = JsonObject(emptyMap()),
    val origin: ActionOrigin,
    val reminderId: String? = null,
)

sealed interface ActionResult {
    data object Done : ActionResult
    data class Failed(val message: String) : ActionResult
}

/** The user's routine: awake window and Do-Not-Disturb windows. */
data class UserProfile(val awake: DailyWindow, val dnd: List<com.yusuaois.stillalive.core.model.data.DndWindow> = emptyList())

interface MetricPublisher {
    /** A point for a `Points` metric of this plugin; `at` defaults to `clock.now()`. */
    suspend fun push(metric: MetricId, value: Double, at: Long? = null)

    /** Runtime definition (scripts); built-in plugins declare their metrics in the manifest. */
    suspend fun define(descriptor: MetricDescriptor)

    /** Provider for a `Custom` metric of this plugin. */
    fun registerProvider(metric: MetricId, provider: MetricProvider)
}

interface StatePublisher {
    /** Opens a segment of [state] with [value] at [at]; `null` closes the open segment. */
    suspend fun set(state: StateId, value: String?, at: Long, confidence: Float? = null)
}

interface EventBus {
    /** Emits an event of this plugin's namespace; `at` defaults to `clock.now()`. */
    suspend fun emit(type: EventType, payload: JsonObject = JsonObject(emptyMap()), at: Long? = null)

    /**
     * Corrects one of this plugin's own events, e.g. a drink entered with the wrong amount; derived metrics recompute.
     * False if the event does not exist; throws if it belongs to another plugin.
     */
    suspend fun update(id: Long, payload: JsonObject, at: Long? = null): Boolean = false

    /** Removes one of this plugin's own events; false if it does not exist, throws if it belongs to another plugin. */
    suspend fun delete(id: Long): Boolean = false
}

interface ActionRegistry {
    fun handle(name: String, handler: suspend (PluginAction) -> ActionResult)
}

interface WidgetPublisher {
    /** Adds the widget, or replaces this plugin's widget with the same id. */
    suspend fun upsert(spec: WidgetSpec)

    /** Replaces this plugin's widget with the same id only if it is on the dashboard (never re-adds a removed one). */
    suspend fun update(spec: WidgetSpec): Boolean

    suspend fun remove(widgetId: String)

    /** IDs of this plugin's widgets that are on the dashboard (scripts: the widget limit). */
    fun ids(): List<String>
}

/** Private key-value storage of one plugin in one realm (size-capped). */
interface KeyValueStore {
    suspend fun get(key: String): JsonElement?
    suspend fun set(key: String, value: JsonElement?)
}

interface PluginLogger {
    fun info(message: String)
    fun warn(message: String, error: Throwable? = null)
    fun error(message: String, error: Throwable? = null)
}

/**
 * Everything a plugin may use; every facet is access-controlled by the host. [export] works only for exporter plugins,
 * [contacts] needs SEND_ALERTS, and [random] is seeded per session and plugin in replays and tests.
 */
interface PluginContext {
    val pluginId: PluginId
    val clock: Clock
    val scope: CoroutineScope
    val data: DataReader
    val metrics: MetricPublisher
    val states: StatePublisher
    val events: EventBus
    val reminders: ReminderClient
    val actions: ActionRegistry
    val widgets: WidgetPublisher
    val settings: PluginSettings
    val storage: KeyValueStore
    val profile: StateFlow<UserProfile>
    val capabilities: StateFlow<Map<Capability, CapabilityStatus>>
    val log: PluginLogger

    val realm: SessionRealm get() = SessionRealm.LIVE

    val export: ExportReader get() = NoExportReader

    val contacts: ContactChannel get() = NoContactChannel

    val random: kotlin.random.Random get() = kotlin.random.Random.Default
}

/** Subscription to events within the plugin's data scopes. */
fun PluginContext.eventsOf(filter: com.yusuaois.stillalive.core.model.query.EventFilter): Flow<com.yusuaois.stillalive.core.model.data.Event> =
    data.eventFlow(filter)
