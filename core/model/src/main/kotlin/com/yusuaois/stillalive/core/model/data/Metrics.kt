package com.yusuaois.stillalive.core.model.data

import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.text.LocalizedText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Kind of value a metric holds. */
@Serializable
enum class ValueType { GAUGE, COUNTER, DURATION, TIMESTAMP, RATIO }

@Serializable
enum class Aggregation {
    @SerialName("sum") SUM,
    @SerialName("avg") AVG,
    @SerialName("min") MIN,
    @SerialName("max") MAX,
    @SerialName("last") LAST,
    @SerialName("count") COUNT,
}

@Serializable
enum class Bucket(val label: String) {
    @SerialName("minute") MINUTE("minute"),
    @SerialName("half_hour") HALF_HOUR("half_hour"),
    @SerialName("hour") HOUR("hour"),
    @SerialName("day") DAY("day"),
}

/** Time masks for time-weighted sources; `AWAKE` = the user's awake window from the profile. */
@Serializable
enum class TimeMask { AWAKE }

@Serializable
enum class PrivacyClass { RAW, PERSONAL, EXPORTABLE }

/** How often a metric changes (informational; shown on the Data page). */
@Serializable
sealed interface Resolution {
    /** Derived exactly from state segments. */
    @Serializable @SerialName("exact") data object Exact : Resolution

    /** One observation per event. */
    @Serializable @SerialName("per_event") data object PerEvent : Resolution

    /** Pushed periodically. */
    @Serializable @SerialName("sampled") data class Sampled(val periodMs: Long) : Resolution
}

/**
 * How an exportable metric is sent: aggregated per time bucket (default 15 min), per local day so far, or — for an
 * alert such as the safety check's — its latest value at once when it changes.
 */
@Serializable
enum class ExportPeriod { BUCKET, DAY, CHANGE }

/**
 * Whether a metric may leave the device: only as its default aggregation per [period], under the telemetry [key].
 * [condition] is shown on the export page when the owner sends only under a condition of its own.
 */
@Serializable
data class ExportPolicy(
    val allowed: Boolean = false,
    val key: String = "",
    val period: ExportPeriod = ExportPeriod.BUCKET,
    val condition: LocalizedText? = null,
) {
    init {
        require(!allowed || KEY.matches(key)) { "Export key '$key' must be camelCase letters and digits (≤ 32)" }
    }

    companion object {
        val None = ExportPolicy()
        private val KEY = Regex("[a-z][A-Za-z0-9]{0,31}")

        fun bucket(key: String) = ExportPolicy(allowed = true, key = key, period = ExportPeriod.BUCKET)
        fun onChange(key: String, condition: LocalizedText? = null) =
            ExportPolicy(allowed = true, key = key, period = ExportPeriod.CHANGE, condition = condition)
        fun day(key: String) = ExportPolicy(allowed = true, key = key, period = ExportPeriod.DAY)
    }
}

/** How a metric is obtained. Declarative sources serialize to JSON, so scripts can declare derived KPIs without code. */
@Serializable
sealed interface MetricSource {
    /** Values pushed through `MetricPublisher.push`. */
    @Serializable @SerialName("points")
    data object Points : MetricSource

    /** Time spent in [values] of [state], clipped to bucket and mask. */
    @Serializable @SerialName("time_in_state")
    data class TimeInState(val state: StateId, val values: Set<String>, val mask: TimeMask? = null) : MetricSource

    /** time(numerator) / time(denominator); denominator `null` = the whole bucket (∩ mask). */
    @Serializable @SerialName("time_share")
    data class TimeShare(
        val state: StateId,
        val numerator: Set<String>,
        val denominator: Set<String>? = null,
        val mask: TimeMask? = null,
    ) : MetricSource

    /** One observation per segment of [values] lasting at least [minDurationMs], attributed by its end. */
    @Serializable @SerialName("segment_durations")
    data class SegmentDurations(val state: StateId, val values: Set<String>, val minDurationMs: Long = 0) : MetricSource

    /** Age of the open segment if its value is in [values], else 0. */
    @Serializable @SerialName("open_segment_age")
    data class OpenSegmentAge(val state: StateId, val values: Set<String>) : MetricSource

    @Serializable @SerialName("event_count")
    data class EventCount(val filter: EventFilter) : MetricSource

    /** One observation per matching event: the numeric payload [field]. */
    @Serializable @SerialName("event_field")
    data class EventField(val filter: EventFilter, val field: String) : MetricSource

    /** count(numerator) / count(denominator) per bucket. */
    @Serializable @SerialName("event_ratio")
    data class EventRatio(val numerator: EventFilter, val denominator: EventFilter) : MetricSource

    /** The owner registers a provider at runtime. */
    @Serializable @SerialName("custom")
    data object Custom : MetricSource
}

/** Returns the aggregations that are meaningful for this source. */
fun MetricSource.supportedAggregations(): Set<Aggregation> = when (this) {
    MetricSource.Points, is MetricSource.EventField -> Aggregation.entries.toSet()
    is MetricSource.TimeInState -> setOf(Aggregation.SUM)
    is MetricSource.TimeShare, is MetricSource.EventRatio -> setOf(Aggregation.AVG)
    is MetricSource.SegmentDurations -> setOf(Aggregation.SUM, Aggregation.AVG, Aggregation.MIN, Aggregation.MAX, Aggregation.COUNT)
    is MetricSource.OpenSegmentAge -> setOf(Aggregation.LAST)
    is MetricSource.EventCount -> setOf(Aggregation.SUM, Aggregation.COUNT)
    MetricSource.Custom -> Aggregation.entries.toSet()
}

@Serializable
data class MetricDescriptor(
    val id: MetricId,
    val displayName: LocalizedText,
    val description: LocalizedText,
    val unit: String,
    val valueType: ValueType,
    val aggregations: Set<Aggregation>,
    val defaultAggregation: Aggregation,
    val resolution: Resolution,
    val source: MetricSource,
    val owner: PluginId,
    val export: ExportPolicy = ExportPolicy.None,
) {
    init {
        require(unit in Units.ALL) { "Unknown unit '$unit' for metric $id" }
        require(aggregations.isNotEmpty() && defaultAggregation in aggregations) { "Default aggregation of $id must be allowed" }
        val unsupported = aggregations - source.supportedAggregations()
        require(unsupported.isEmpty()) { "Metric $id: aggregations $unsupported are not meaningful for ${source::class.simpleName}" }
    }
}
