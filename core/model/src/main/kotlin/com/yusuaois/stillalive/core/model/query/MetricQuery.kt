package com.yusuaois.stillalive.core.model.query

import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.Bucket
import com.yusuaois.stillalive.core.model.id.MetricId
import kotlinx.serialization.Serializable
import kotlin.time.Duration

/**
 * A metric query, e.g. `{"metric": "sedentary.sitting_time", "range": "today", "bucket": "hour", "agg": "sum"}`.
 * [offset] shifts the range into the past (`-1d` = same period yesterday); null [bucket] = one value, null [agg] = default.
 */
@Serializable
data class MetricQuery(
    val metric: MetricId,
    val range: TimeRange,
    @Serializable(with = DurationTextSerializer::class)
    val offset: Duration? = null,
    val bucket: Bucket? = null,
    val agg: Aggregation? = null,
) {
    init {
        require(offset == null || !offset.isPositive()) { "offset shifts into the past and must not be positive" }
    }
}

@Serializable
data class BucketValue(val start: Long, val end: Long, val value: Double?)

@Serializable
data class SeriesSummary(val min: Double?, val max: Double?, val mean: Double?, val sum: Double?, val count: Int)

/** Query result: `value` for unbucketed queries, `buckets` for bucketed ones. */
@Serializable
data class MetricSeries(
    val metric: MetricId,
    val unit: String,
    val agg: Aggregation,
    val bucket: Bucket?,
    val from: Long,
    val to: Long,
    val value: Double?,
    val buckets: List<BucketValue>,
    val summary: SeriesSummary?,
    val computedAt: Long,
)
