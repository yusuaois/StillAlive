package com.yusuaois.stillalive.core.datahub.store

import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.data.StateSegment
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.query.EventFilter
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.JsonObject

/**
 * In-memory store ports for tests and the REPLAY realm, with the same contract as the Room stores. Uses a plain lock
 * and never suspends, so tracked dispatchers see all work of a virtual-time session.
 */
class InMemoryStores : RealmStores {
    private val lock = Any()
    private val eventList = mutableListOf<Event>()
    private val segmentLists = mutableMapOf<StateId, MutableList<StateSegment>>()
    private val pointLists = mutableMapOf<MetricId, MutableList<MetricPoint>>()
    private var nextEventId = 1L

    private val changeFlow = MutableSharedFlow<DataChange>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val changes: Flow<DataChange> = changeFlow.asSharedFlow()

    override val events: EventStore = object : EventStore {
        override suspend fun append(event: Event): Event {
            val stored = synchronized(lock) {
                val e = event.copy(id = nextEventId++)
                val index = eventList.indexOfLast { it.at <= e.at } + 1
                eventList.add(index, e)
                e
            }
            changeFlow.tryEmit(DataChange.EventAppended(stored.type.value))
            return stored
        }

        override suspend fun query(filter: EventFilter?, from: Long, to: Long, limit: Int, newestFirst: Boolean): List<Event> =
            synchronized(lock) {
                val matching = eventList.filter { it.at in from until to && (filter == null || filter.matches(it)) }
                if (newestFirst) matching.asReversed().take(limit) else matching.take(limit)
            }

        override suspend fun deleteBetween(from: Long, to: Long) {
            synchronized(lock) { eventList.removeAll { it.at in from until to } }
            changeFlow.tryEmit(DataChange.Cleared)
        }

        override suspend fun get(id: Long): Event? = synchronized(lock) { eventList.firstOrNull { it.id == id } }

        override suspend fun update(id: Long, at: Long, payload: JsonObject): Event? {
            val updated = synchronized(lock) {
                val index = eventList.indexOfFirst { it.id == id }
                if (index < 0) return null
                val e = eventList.removeAt(index).copy(at = at, payload = payload)
                val position = eventList.indexOfLast { it.at < e.at || (it.at == e.at && it.id < e.id) } + 1
                eventList.add(position, e)
                e
            }
            changeFlow.tryEmit(DataChange.EventChanged(updated.type.value))
            return updated
        }

        override suspend fun delete(id: Long): Event? {
            val removed = synchronized(lock) {
                val index = eventList.indexOfFirst { it.id == id }
                if (index < 0) return null
                eventList.removeAt(index)
            }
            changeFlow.tryEmit(DataChange.EventChanged(removed.type.value))
            return removed
        }
    }

    override val segments: SegmentStore = object : SegmentStore {
        override suspend fun transition(state: StateId, value: String?, at: Long, confidence: Float?): StateSegment? {
            val opened = synchronized(lock) {
                val list = segmentLists.getOrPut(state) { mutableListOf() }
                val open = list.lastOrNull()?.takeIf { it.isOpen }
                if (open != null && open.value == value) return@synchronized open
                if (open != null) list[list.lastIndex] = open.copy(end = maxOf(at, open.start))
                value?.let { StateSegment(state, it, maxOf(at, open?.start ?: at), null, confidence).also(list::add) }
            }
            changeFlow.tryEmit(DataChange.SegmentChanged(state))
            return opened
        }

        override suspend fun open(state: StateId): StateSegment? =
            synchronized(lock) { segmentLists[state]?.lastOrNull()?.takeIf { it.isOpen } }

        override suspend fun allOpen(): List<StateSegment> =
            synchronized(lock) { segmentLists.values.mapNotNull { list -> list.lastOrNull()?.takeIf { it.isOpen } } }

        override suspend fun overlapping(state: StateId, from: Long, to: Long): List<StateSegment> =
            synchronized(lock) { segmentLists[state].orEmpty().filter { s -> s.start < to && (s.end ?: Long.MAX_VALUE) > from } }

        override suspend fun closedEndingIn(state: StateId, from: Long, to: Long): List<StateSegment> =
            synchronized(lock) { segmentLists[state].orEmpty().filter { s -> s.end?.let { it in from until to } == true } }

        override suspend fun deleteBetween(from: Long, to: Long) {
            synchronized(lock) {
                segmentLists.values.forEach { list -> list.removeAll { it.start >= from && (it.end ?: Long.MAX_VALUE) <= to } }
            }
            changeFlow.tryEmit(DataChange.Cleared)
        }
    }

    override val points: PointStore = object : PointStore {
        override suspend fun add(point: MetricPoint) {
            synchronized(lock) {
                val list = pointLists.getOrPut(point.metric) { mutableListOf() }
                val index = list.indexOfLast { it.at <= point.at } + 1
                list.add(index, point)
            }
            changeFlow.tryEmit(DataChange.PointAdded(point.metric))
        }

        override suspend fun query(metric: MetricId, from: Long, to: Long): List<MetricPoint> =
            synchronized(lock) { pointLists[metric].orEmpty().filter { it.at in from until to } }

        override suspend fun deleteBetween(from: Long, to: Long) {
            synchronized(lock) { pointLists.values.forEach { list -> list.removeAll { it.at in from until to } } }
            changeFlow.tryEmit(DataChange.Cleared)
        }
    }
}
