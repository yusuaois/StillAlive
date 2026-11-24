package com.yusuaois.stillalive.core.pluginapi

import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.data.PostureSnapshot
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.data.StateSegment
import com.yusuaois.stillalive.core.model.data.StateSnapshot
import com.yusuaois.stillalive.core.model.data.StreamDescriptor
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.id.StreamId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.MetricSeries
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.widget.WidgetCatalog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map

/**
 * The only way to read data. Plugins get an access-controlled instance filtered by their manifest's data scopes;
 * the UI uses the same API.
 */
interface DataReader {
    /** Live stream of sensor data, classifier output or states. */
    fun <T : Any> stream(id: StreamId<T>): Flow<T>

    /** Current posture with its start time and confidence. */
    fun posture(): StateFlow<PostureSnapshot>

    /** Current value of any state. */
    fun state(id: StateId): StateFlow<StateSnapshot>

    suspend fun query(q: MetricQuery): MetricSeries

    /** History plus live updates (throttled). */
    fun observe(q: MetricQuery): Flow<MetricSeries>

    suspend fun events(filter: EventFilter, range: TimeRange, limit: Int = 200): List<Event>

    fun eventFlow(filter: EventFilter): Flow<Event>

    /** New points of a `Points` metric as they are pushed (live, no history), so a plugin can react without polling. */
    fun pointFlow(metric: MetricId): Flow<MetricPoint> = emptyFlow()

    /** Emits whenever an event of [filter]'s type is added, corrected or removed (refreshes lists of records). */
    fun eventChanges(filter: EventFilter): Flow<Unit> = eventFlow(filter).map { }

    suspend fun segments(state: StateId, range: TimeRange): List<StateSegment>

    fun catalog(): DataCatalogView
}

/**
 * Read-only view of every registered data item — also the live documentation of the scripting API, and what widget
 * specs are validated against.
 */
interface DataCatalogView : WidgetCatalog {
    val metrics: List<MetricDescriptor>
    val states: List<StateDescriptor>
    val events: List<EventDescriptor>
    val streams: List<StreamDescriptor>
    override fun metric(id: MetricId): MetricDescriptor?
    override fun state(id: StateId): StateDescriptor?
    override fun event(type: EventType): EventDescriptor?
}
