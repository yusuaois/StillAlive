package com.yusuaois.stillalive.core.model.data

import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** A timestamped event (epoch ms); `id` is assigned by the store, 0 = not stored yet. */
@Serializable
data class Event(
    val id: Long = 0,
    val type: EventType,
    val at: Long,
    val source: PluginId,
    val payload: JsonObject = JsonObject(emptyMap()),
)

/** A state segment, half-open `[start, end)` in epoch ms; `end == null` while the segment is open. */
@Serializable
data class StateSegment(
    val state: StateId,
    val value: String,
    val start: Long,
    val end: Long? = null,
    val confidence: Float? = null,
) {
    init { require(end == null || end >= start) { "Segment ends before it starts: $this" } }

    val isOpen: Boolean get() = end == null

    /** End time, treating an open segment as ending at [now]. */
    fun endOr(now: Long): Long = end ?: maxOf(now, start)
}

/** A metric value pushed by a plugin or script (metric source `Points`). */
@Serializable
data class MetricPoint(val metric: MetricId, val at: Long, val value: Double)
