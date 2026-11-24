package com.yusuaois.stillalive.core.datahub

import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.datahub.query.QueryEngine
import com.yusuaois.stillalive.core.datahub.store.DataChange
import com.yusuaois.stillalive.core.datahub.store.RealmStores
import com.yusuaois.stillalive.core.model.data.DailyWindow
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.PostureSnapshot
import com.yusuaois.stillalive.core.model.data.StateSegment
import com.yusuaois.stillalive.core.model.data.StateSnapshot
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.id.StreamId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.MetricSeries
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.pluginapi.DataCatalogView
import com.yusuaois.stillalive.core.pluginapi.DataReader
import com.yusuaois.stillalive.core.pluginapi.MetricProvider
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The single source of data for plugins, scripts and UI: a [DataReader] on top of the stores of one realm. Core
 * components write through [setState], [appendEvent], [pushPoint], [publish] and [updatePosture].
 */
class DataHub(
    private val clock: Clock,
    val catalogRegistry: DataCatalog,
    private val stores: RealmStores,
    awakeWindow: () -> DailyWindow,
    private val wallTime: WallTimeSource,
    private val observeThrottle: Duration = 250.milliseconds,
) : DataReader {

    private val providers = ConcurrentHashMap<MetricId, MetricProvider>()
    private val engine = QueryEngine(clock, catalogRegistry, stores, awakeWindow) { providers[it] }
    private val postureState = MutableStateFlow(PostureSnapshot.unknown(clock.now()))
    private val stateFlows = ConcurrentHashMap<StateId, MutableStateFlow<StateSnapshot>>()
    private val eventBus = MutableSharedFlow<Event>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val pointBus = MutableSharedFlow<MetricPoint>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val streamFlows = ConcurrentHashMap<String, MutableSharedFlow<Any>>()

    /** Opens a segment with [value] at [at] (closing the previous one); `null` closes. */
    suspend fun setState(state: StateId, value: String?, at: Long, confidence: Float? = null): StateSegment? {
        val segment = stores.segments.transition(state, value, at, confidence)
        stateFlow(state).value = StateSnapshot(state, segment?.value, segment?.start, segment?.confidence)
        return segment
    }

    suspend fun appendEvent(event: Event): Event = stores.events.append(event).also { eventBus.tryEmit(it) }

    /** Corrects an event (time and payload); the caller checks ownership. Null if there is no such event. */
    suspend fun updateEvent(id: Long, at: Long, payload: JsonObject): Event? = stores.events.update(id, at, payload)

    /** Removes an event; the caller checks ownership. Null if there is no such event. */
    suspend fun deleteEvent(id: Long): Event? = stores.events.delete(id)

    suspend fun event(id: Long): Event? = stores.events.get(id)

    suspend fun pushPoint(point: MetricPoint) {
        stores.points.add(point)
        pointBus.tryEmit(point)
    }

    override fun pointFlow(metric: MetricId): Flow<MetricPoint> = pointBus.asSharedFlow().filter { it.metric == metric }

    fun updatePosture(snapshot: PostureSnapshot) {
        postureState.value = snapshot
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> publish(stream: StreamId<T>, value: T) {
        streamFlow(stream.value).tryEmit(value)
    }

    fun registerProvider(metric: MetricId, provider: MetricProvider) {
        providers[metric] = provider
    }

    /** Every event as it is appended — debug page only; plugins read through filters within their data scopes. */
    fun allEvents(): Flow<Event> = eventBus.asSharedFlow()

    /** The newest [limit] events of all types up to now, newest first — debug page only. */
    suspend fun recentEvents(limit: Int): List<Event> = stores.events.query(null, 0, clock.now() + 1, limit, newestFirst = true)

    /** Deletes events, segments and points in `[from, to)` (epoch ms); used by debug resets and replay restarts. */
    suspend fun clear(from: Long, to: Long) {
        stores.events.deleteBetween(from, to)
        stores.segments.deleteBetween(from, to)
        stores.points.deleteBetween(from, to)
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> stream(id: StreamId<T>): Flow<T> = streamFlow(id.value).asSharedFlow() as Flow<T>

    override fun posture(): StateFlow<PostureSnapshot> = postureState.asStateFlow()

    override fun state(id: StateId): StateFlow<StateSnapshot> = stateFlow(id).asStateFlow()

    override suspend fun query(q: MetricQuery): MetricSeries = engine.evaluate(q)

    override fun observe(q: MetricQuery): Flow<MetricSeries> = channelFlow {
        val descriptor = catalogRegistry.metric(q.metric)
        send(engine.evaluate(q))
        val source = descriptor?.source
        val dataChanges = stores.changes.filter { change -> descriptor == null || affects(source!!, q.metric, change) }.map { }
        val ticks = if (source != null && timeDependent(source) && touchesNow(q.range)) clock.ticks(1.seconds).map { } else emptyFlow()
        val catalogChanges = catalogRegistry.version.drop(1).map { }
        merge(dataChanges, ticks, catalogChanges).conflate().collect {
            wallTime.sleep(observeThrottle)
            send(engine.evaluate(q))
        }
    }.distinctUntilChanged { old, new -> old.copy(computedAt = 0) == new.copy(computedAt = 0) }

    override suspend fun events(filter: EventFilter, range: TimeRange, limit: Int): List<Event> {
        val (from, to) = QueryEngine.resolve(range, null, clock.now(), clock.zone)
        return stores.events.query(filter, from, to, limit, newestFirst = true).sortedWith(compareBy({ it.at }, { it.id }))
    }

    override fun eventFlow(filter: EventFilter): Flow<Event> = eventBus.asSharedFlow().filter(filter::matches)

    /** New, corrected and removed events of [filter]'s type (lists of records refresh on it). */
    override fun eventChanges(filter: EventFilter): Flow<Unit> = merge(
        eventFlow(filter).map { },
        stores.changes.filter { it == DataChange.Cleared || (it is DataChange.EventChanged && filter.matchesType(it.type)) }.map { },
    )

    override suspend fun segments(state: StateId, range: TimeRange): List<StateSegment> {
        val (from, to) = QueryEngine.resolve(range, null, clock.now(), clock.zone)
        return stores.segments.overlapping(state, from, to)
    }

    override fun catalog(): DataCatalogView = catalogRegistry

    private fun stateFlow(id: StateId) = stateFlows.getOrPut(id) { MutableStateFlow(StateSnapshot(id, null, null)) }

    private fun streamFlow(id: String) = streamFlows.getOrPut(id) {
        MutableSharedFlow(replay = 1, extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }

    private fun affects(source: MetricSource, metric: MetricId, change: DataChange): Boolean = when (change) {
        DataChange.Cleared -> true
        is DataChange.PointAdded -> source == MetricSource.Points && change.metric == metric || source == MetricSource.Custom
        is DataChange.SegmentChanged -> when (source) {
            is MetricSource.TimeInState -> source.state == change.state
            is MetricSource.TimeShare -> source.state == change.state
            is MetricSource.SegmentDurations -> source.state == change.state
            is MetricSource.OpenSegmentAge -> source.state == change.state
            MetricSource.Custom -> true
            else -> false
        }
        is DataChange.EventAppended -> eventAffects(source, change.type)
        is DataChange.EventChanged -> eventAffects(source, change.type)
    }

    private fun eventAffects(source: MetricSource, type: String): Boolean = when (source) {
        is MetricSource.EventCount -> source.filter.matchesType(type)
        is MetricSource.EventField -> source.filter.matchesType(type)
        is MetricSource.EventRatio -> source.numerator.matchesType(type) || source.denominator.matchesType(type)
        MetricSource.Custom -> true
        else -> false
    }

    private fun timeDependent(source: MetricSource) = source is MetricSource.TimeInState || source is MetricSource.TimeShare ||
        source is MetricSource.SegmentDurations || source is MetricSource.OpenSegmentAge || source == MetricSource.Custom

    private fun touchesNow(range: TimeRange) = range !is TimeRange.Yesterday && range !is TimeRange.Absolute
}
