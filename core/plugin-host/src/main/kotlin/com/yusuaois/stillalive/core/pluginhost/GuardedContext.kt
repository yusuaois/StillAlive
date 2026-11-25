package com.yusuaois.stillalive.core.pluginhost

import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.datahub.DataHub
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.PostureSnapshot
import com.yusuaois.stillalive.core.model.data.PrivacyClass
import com.yusuaois.stillalive.core.model.data.StateSegment
import com.yusuaois.stillalive.core.model.data.StateSnapshot
import com.yusuaois.stillalive.core.model.id.DataIds
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.id.StreamId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.MetricSeries
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.notify.ReminderEngine
import com.yusuaois.stillalive.core.pluginapi.AccessDeniedException
import com.yusuaois.stillalive.core.pluginapi.ActionRegistry
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginapi.DataCatalogView
import com.yusuaois.stillalive.core.pluginapi.DataReader
import com.yusuaois.stillalive.core.pluginapi.EventBus
import com.yusuaois.stillalive.core.pluginapi.ExportReader
import com.yusuaois.stillalive.core.pluginapi.KeyValueStore
import com.yusuaois.stillalive.core.pluginapi.MetricProvider
import com.yusuaois.stillalive.core.pluginapi.MetricPublisher
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.pluginapi.PluginContext
import com.yusuaois.stillalive.core.pluginapi.PluginKind
import com.yusuaois.stillalive.core.pluginapi.PluginLogger
import com.yusuaois.stillalive.core.pluginapi.PluginManifest
import com.yusuaois.stillalive.core.pluginapi.PluginSettings
import com.yusuaois.stillalive.core.pluginapi.ReminderClient
import com.yusuaois.stillalive.core.pluginapi.ReminderOutcome
import com.yusuaois.stillalive.core.pluginapi.ReminderRequest
import com.yusuaois.stillalive.core.pluginapi.SessionRealm
import com.yusuaois.stillalive.core.pluginapi.StatePublisher
import com.yusuaois.stillalive.core.pluginapi.UserProfile
import com.yusuaois.stillalive.core.pluginapi.WidgetPublisher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/**
 * The [PluginContext] given to one plugin: every facet checks namespaces and data scopes on every call and throws
 * [AccessDeniedException] otherwise.
 */
internal class GuardedContext(
    private val manifest: PluginManifest,
    override val clock: Clock,
    override val scope: CoroutineScope,
    private val hub: DataHub,
    private val engine: ReminderEngine,
    override val settings: PluginSettings,
    override val storage: KeyValueStore,
    override val profile: StateFlow<UserProfile>,
    override val capabilities: StateFlow<Map<Capability, CapabilityStatus>>,
    private val dashboard: DashboardStore,
    private val registerAction: (String, suspend (PluginAction) -> ActionResult) -> Unit,
    logger: Logger,
    override val realm: SessionRealm = SessionRealm.LIVE,
    override val export: ExportReader = com.yusuaois.stillalive.core.pluginapi.NoExportReader,
    override val contacts: com.yusuaois.stillalive.core.pluginapi.ContactChannel = com.yusuaois.stillalive.core.pluginapi.NoContactChannel,
    override val random: kotlin.random.Random = kotlin.random.Random.Default,
) : PluginContext {

    override val pluginId: PluginId = manifest.id
    private val namespace = manifest.id.value

    private fun ownId(id: String, what: String) {
        if (!DataIds.belongsTo(id, namespace)) throw AccessDeniedException("${manifest.id} may not write $what $id (outside its namespace)")
    }

    private fun readable(id: String) {
        if (DataIds.belongsTo(id, namespace)) return
        if (manifest.dataAccess.none { it.matches(id) }) throw AccessDeniedException("${manifest.id} may not read $id (not in its data scopes)")
    }

    override val data: DataReader = object : DataReader {
        override fun <T : Any> stream(id: StreamId<T>): Flow<T> {
            readable(id.value)
            if (manifest.kind == PluginKind.SCRIPT) {
                val privacy = hub.catalog().streams.firstOrNull { it.id == id.value }?.privacy
                if (privacy == null || privacy == PrivacyClass.RAW) throw AccessDeniedException("Scripts cannot read the raw stream $id")
            }
            return hub.stream(id)
        }
        override fun posture(): StateFlow<PostureSnapshot> = hub.posture().also { readable(POSTURE) }
        override fun state(id: StateId): StateFlow<StateSnapshot> = hub.state(id).also { readable(id.value) }
        override suspend fun query(q: MetricQuery): MetricSeries { readable(q.metric.value); return hub.query(q) }
        override fun observe(q: MetricQuery): Flow<MetricSeries> = hub.observe(q).also { readable(q.metric.value) }
        override suspend fun events(filter: EventFilter, range: TimeRange, limit: Int): List<Event> { readable(filter.type.removeSuffix(".*") + if (filter.isPrefix) ".x" else ""); return hub.events(filter, range, limit) }
        override fun eventFlow(filter: EventFilter): Flow<Event> = hub.eventFlow(filter).also { readable(filter.type.removeSuffix(".*") + if (filter.isPrefix) ".x" else "") }
        override fun pointFlow(metric: MetricId): Flow<MetricPoint> = hub.pointFlow(metric).also { readable(metric.value) }
        override fun eventChanges(filter: EventFilter): Flow<Unit> = hub.eventChanges(filter).also { readable(filter.type.removeSuffix(".*") + if (filter.isPrefix) ".x" else "") }
        override suspend fun segments(state: StateId, range: TimeRange): List<StateSegment> { readable(state.value); return hub.segments(state, range) }
        override fun catalog(): DataCatalogView = hub.catalog()
    }

    override val metrics: MetricPublisher = object : MetricPublisher {
        override suspend fun push(metric: MetricId, value: Double, at: Long?) {
            ownId(metric.value, "metric")
            val descriptor = hub.catalog().metric(metric) ?: throw AccessDeniedException("Metric $metric is not declared")
            if (descriptor.source != MetricSource.Points) throw AccessDeniedException("Metric $metric is derived, values cannot be pushed")
            hub.pushPoint(MetricPoint(metric, at ?: clock.now(), value))
        }

        override suspend fun define(descriptor: MetricDescriptor) {
            if (manifest.kind != PluginKind.SCRIPT) throw AccessDeniedException("Built-in plugins declare metrics in their manifest")
            ownId(descriptor.id.value, "metric")
            if (descriptor.export.allowed) throw AccessDeniedException("Scripts cannot declare exportable metrics (${descriptor.id})")
            hub.catalogRegistry.register(manifest.id, metrics = listOf(descriptor))
        }

        override fun registerProvider(metric: MetricId, provider: MetricProvider) {
            ownId(metric.value, "metric")
            hub.registerProvider(metric, provider)
        }
    }

    override val states: StatePublisher = object : StatePublisher {
        override suspend fun set(state: StateId, value: String?, at: Long, confidence: Float?) {
            ownId(state.value, "state")
            val descriptor = hub.catalog().state(state) ?: throw AccessDeniedException("State $state is not declared")
            if (value != null && !descriptor.allows(value)) throw IllegalArgumentException("$value is not a value of $state")
            hub.setState(state, value, at, confidence)
        }
    }

    override val events: EventBus = object : EventBus {
        override suspend fun emit(type: EventType, payload: JsonObject, at: Long?) {
            ownId(type.value, "event")
            if (manifest.kind != PluginKind.SCRIPT && hub.catalog().event(type) == null) throw AccessDeniedException("Event $type is not declared")
            hub.appendEvent(Event(type = type, at = at ?: clock.now(), source = manifest.id, payload = payload))
        }

        override suspend fun update(id: Long, payload: JsonObject, at: Long?): Boolean {
            val existing = hub.event(id) ?: return false
            ownEvent(existing)
            return hub.updateEvent(id, at ?: existing.at, payload) != null
        }

        override suspend fun delete(id: Long): Boolean {
            val existing = hub.event(id) ?: return false
            ownEvent(existing)
            return hub.deleteEvent(id) != null
        }

        private fun ownEvent(event: Event) {
            if (event.source != manifest.id || !DataIds.belongsTo(event.type.value, namespace)) {
                throw AccessDeniedException("${manifest.id} may not change event ${event.id} of ${event.source}")
            }
        }
    }

    override val reminders: ReminderClient = object : ReminderClient {
        override suspend fun schedule(request: ReminderRequest) {
            if (manifest.reminderCategories.none { it.id == request.category }) throw AccessDeniedException("Category ${request.category} is not declared by ${manifest.id}")
            engine.schedule(manifest.id, request)
        }
        override suspend fun cancel(key: String) = engine.cancel(manifest.id, key)
        override suspend fun resolve(key: String, reason: String?) = engine.resolve(manifest.id, key, reason)
        override fun outcomes(): Flow<ReminderOutcome> = engine.outcomes(manifest.id)
    }

    override val actions: ActionRegistry = object : ActionRegistry {
        override fun handle(name: String, handler: suspend (PluginAction) -> ActionResult) = registerAction(name, handler)
    }

    override val widgets: WidgetPublisher = object : WidgetPublisher {
        override suspend fun upsert(spec: WidgetSpec) = dashboard.upsert(manifest.id, spec)

        override suspend fun update(spec: WidgetSpec): Boolean {
            if (dashboard.entries.value.none { it.owner == manifest.id && it.spec.id == spec.id }) return false
            dashboard.upsert(manifest.id, spec)
            return true
        }

        override suspend fun remove(widgetId: String) = dashboard.remove(manifest.id, widgetId)

        override fun ids(): List<String> = dashboard.entries.value.filter { it.owner == manifest.id }.map { it.spec.id }
    }

    override val log: PluginLogger = object : PluginLogger {
        private val tag = "plugin/${manifest.id.value}"
        override fun info(message: String) = logger.info(tag, message)
        override fun warn(message: String, error: Throwable?) = logger.warn(tag, message, error)
        override fun error(message: String, error: Throwable?) = logger.error(tag, message, error)
    }

    private companion object {
        const val POSTURE = "core.activity.posture"
    }
}
