package com.yusuaois.stillalive.core.datahub.store

import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.data.StateSegment
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.query.EventFilter
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

/**
 * Event persistence port of the DataHub, implemented by Room in `:core:database` and by [InMemoryStores].
 * Time ranges of all stores are half-open `[from, to)` in epoch ms; raw sensor data has no store.
 */
interface EventStore {
    /** Stores the event and returns it with its assigned id. */
    suspend fun append(event: Event): Event

    /**
     * Matching events with `at` in [from, to), ordered by (`at`, `id`) — ascending, or descending if [newestFirst] —
     * at most [limit]. Ids are assigned in insertion order, so events with equal timestamps keep their order.
     */
    suspend fun query(filter: EventFilter?, from: Long, to: Long, limit: Int = Int.MAX_VALUE, newestFirst: Boolean = false): List<Event>

    suspend fun deleteBetween(from: Long, to: Long)

    suspend fun get(id: Long): Event?

    /** Corrects time and payload of the event [id]; returns the new version, or null if there is no such event. */
    suspend fun update(id: Long, at: Long, payload: JsonObject): Event?

    /** Removes the event [id]; returns it, or null if there is no such event. */
    suspend fun delete(id: Long): Event?
}

interface SegmentStore {
    /**
     * Closes the open segment of [state] at [at] (if any) and opens a new one with [value]; `value == null` only
     * closes. Returns the opened segment. A transition to the value that is already open is ignored.
     */
    suspend fun transition(state: StateId, value: String?, at: Long, confidence: Float? = null): StateSegment?

    suspend fun open(state: StateId): StateSegment?

    /** All open segments of all states (session stop and recovery after process death). */
    suspend fun allOpen(): List<StateSegment>

    /** Segments with start < to and (end == null or end > from), ascending by start. */
    suspend fun overlapping(state: StateId, from: Long, to: Long): List<StateSegment>

    /** Closed segments with end in [from, to), ascending by end. */
    suspend fun closedEndingIn(state: StateId, from: Long, to: Long): List<StateSegment>

    suspend fun deleteBetween(from: Long, to: Long)
}

interface PointStore {
    suspend fun add(point: MetricPoint)

    /** Points with `at` in [from, to), ascending. */
    suspend fun query(metric: MetricId, from: Long, to: Long): List<MetricPoint>

    suspend fun deleteBetween(from: Long, to: Long)
}

/** What changed — the DataHub re-evaluates observed queries whose inputs are affected. */
sealed interface DataChange {
    data class EventAppended(val type: String) : DataChange

    /** An event of [type] was corrected or removed. */
    data class EventChanged(val type: String) : DataChange
    data class SegmentChanged(val state: StateId) : DataChange
    data class PointAdded(val metric: MetricId) : DataChange
    data object Cleared : DataChange
}

/** The stores of one data realm plus their change feed. */
interface RealmStores {
    val events: EventStore
    val segments: SegmentStore
    val points: PointStore
    val changes: Flow<DataChange>
}
