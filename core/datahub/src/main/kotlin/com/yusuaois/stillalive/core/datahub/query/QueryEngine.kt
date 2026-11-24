package com.yusuaois.stillalive.core.datahub.query

import com.yusuaois.stillalive.core.datahub.store.RealmStores
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.Bucket
import com.yusuaois.stillalive.core.model.data.DailyWindow
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.StateSegment
import com.yusuaois.stillalive.core.model.data.TimeMask
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.query.BucketValue
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.MetricSeries
import com.yusuaois.stillalive.core.model.query.SeriesSummary
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.pluginapi.DataCatalogView
import com.yusuaois.stillalive.core.pluginapi.MetricProvider
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.time.Duration

/** Thrown for queries that the metric's contract does not allow (unknown metric, aggregation, bucket). */
class InvalidQueryException(message: String) : IllegalArgumentException(message)

/**
 * Evaluates metric queries exactly: resolves the range against the session clock, splits it into DST-safe local-time
 * buckets, clips segments at bucket edges, treats open segments as ending at `now`, and aggregates per metric source.
 */
class QueryEngine(
    private val clock: Clock,
    private val catalog: DataCatalogView,
    private val stores: RealmStores,
    private val awakeWindow: () -> DailyWindow,
    private val providers: (MetricId) -> MetricProvider?,
) {
    private data class Obs(val at: Long, val value: Double)

    suspend fun evaluate(q: MetricQuery): MetricSeries {
        val descriptor = catalog.metric(q.metric) ?: throw InvalidQueryException("Unknown metric ${q.metric}")
        val agg = q.agg ?: descriptor.defaultAggregation
        if (agg !in descriptor.aggregations) throw InvalidQueryException("Aggregation $agg is not allowed for ${q.metric} (allowed: ${descriptor.aggregations})")
        if (q.bucket != null && descriptor.source is MetricSource.OpenSegmentAge) throw InvalidQueryException("${q.metric} only supports unbucketed queries")
        val now = clock.now()
        val zone = clock.zone
        val (from, to) = resolve(q.range, q.offset, now, zone)
        return if (q.bucket == null) {
            MetricSeries(q.metric, descriptor.unit, agg, null, from, to, window(descriptor, agg, from, to, now, to), emptyList(), null, now)
        } else {
            val buckets = buckets(from, to, q.bucket!!, zone).map { (start, end) ->
                BucketValue(start, end, window(descriptor, agg, maxOf(start, from), minOf(end, to), now, to))
            }
            val values = buckets.mapNotNull { it.value }
            val summary = SeriesSummary(
                min = values.minOrNull(), max = values.maxOrNull(),
                mean = if (values.isEmpty()) null else values.average(),
                sum = if (values.isEmpty()) null else values.sum(), count = values.size,
            )
            MetricSeries(q.metric, descriptor.unit, agg, q.bucket, from, to, null, buckets, summary, now)
        }
    }

    /** Value of one window [a, b) of the query range; [rangeEnd] is the end of the whole range. */
    private suspend fun window(d: MetricDescriptor, agg: Aggregation, a: Long, b: Long, now: Long, rangeEnd: Long): Double? {
        if (b <= a) return when (agg) { Aggregation.SUM, Aggregation.COUNT -> 0.0; else -> null }
        return when (val s = d.source) {
            MetricSource.Points -> aggregate(stores.points.query(d.id, a, b).map { Obs(it.at, it.value) }, agg)
            is MetricSource.TimeInState -> timeIn(s.state, s.values, a, minOf(b, now), s.mask, now).toDouble()
            is MetricSource.TimeShare -> {
                val end = minOf(b, now)
                val num = timeIn(s.state, s.numerator, a, end, s.mask, now)
                val den = if (s.denominator == null) masked(a, end, s.mask) else timeIn(s.state, s.denominator!!, a, end, s.mask, now)
                if (den == 0L) null else num.toDouble() / den
            }
            is MetricSource.SegmentDurations -> aggregate(segmentDurations(s.state, s.values, s.minDurationMs, a, b, now), agg)
            is MetricSource.OpenSegmentAge -> openSegmentAge(s.state, s.values, minOf(now, rangeEnd))
            is MetricSource.EventCount -> aggregate(events(s.filter, a, b).map { Obs(it.at, 1.0) }, agg)
            is MetricSource.EventField -> aggregate(
                events(s.filter, a, b).mapNotNull { e -> e.payload[s.field]?.jsonPrimitive?.doubleOrNull?.let { Obs(e.at, it) } }, agg,
            )
            is MetricSource.EventRatio -> {
                val den = events(s.denominator, a, b).size
                if (den == 0) null else events(s.numerator, a, b).size.toDouble() / den
            }
            MetricSource.Custom -> providers(d.id)?.evaluate(a, b, agg)
        }
    }

    private fun aggregate(observations: List<Obs>, agg: Aggregation): Double? = when (agg) {
        Aggregation.SUM -> observations.sumOf { it.value }
        Aggregation.COUNT -> observations.size.toDouble()
        Aggregation.AVG -> if (observations.isEmpty()) null else observations.sumOf { it.value } / observations.size
        Aggregation.MIN -> observations.minOfOrNull { it.value }
        Aggregation.MAX -> observations.maxOfOrNull { it.value }
        Aggregation.LAST -> observations.maxByOrNull { it.at }?.value
    }

    private suspend fun events(filter: EventFilter, a: Long, b: Long) = stores.events.query(filter, a, b)

    /** Milliseconds of [values] of [state] within [a, b) ∩ mask. */
    private suspend fun timeIn(state: StateId, values: Set<String>, a: Long, b: Long, mask: TimeMask?, now: Long): Long {
        if (b <= a) return 0
        val windows = maskIntervals(a, b, mask)
        var total = 0L
        for (segment in stores.segments.overlapping(state, a, b)) {
            if (segment.value !in values) continue
            val start = maxOf(segment.start, a)
            val end = minOf(segment.endOr(now), b)
            for (w in windows) total += overlap(start, end, w.first, w.last + 1)
        }
        return total
    }

    private fun masked(a: Long, b: Long, mask: TimeMask?): Long =
        if (b <= a) 0 else maskIntervals(a, b, mask).sumOf { overlap(a, b, it.first, it.last + 1) }

    private fun maskIntervals(a: Long, b: Long, mask: TimeMask?): List<LongRange> {
        if (mask == null) return listOf(a until b)
        val window = awakeWindow()
        val zone = clock.zone
        val firstDate = Instant.ofEpochMilli(a).atZone(zone).toLocalDate().minusDays(1)
        val lastDate = Instant.ofEpochMilli(b).atZone(zone).toLocalDate()
        val out = mutableListOf<LongRange>()
        var date = firstDate
        while (!date.isAfter(lastDate)) {
            val occurrence = window.occurrence(date, zone)
            if (occurrence.first < b && occurrence.last + 1 > a) out += occurrence
            date = date.plusDays(1)
        }
        return out
    }

    private suspend fun segmentDurations(state: StateId, values: Set<String>, min: Long, a: Long, b: Long, now: Long): List<Obs> {
        val closed = stores.segments.closedEndingIn(state, a, b)
            .filter { it.value in values }
            .map { Obs(it.end!!, (it.end!! - it.start).toDouble()) }
        val open = stores.segments.open(state)
            ?.takeIf { it.value in values && now in a..b }
            ?.let { Obs(now, (now - it.start).toDouble()) }
        return (closed + listOfNotNull(open)).filter { it.value >= min }
    }

    private suspend fun openSegmentAge(state: StateId, values: Set<String>, at: Long): Double {
        val covering: StateSegment? = stores.segments.overlapping(state, at, at + 1).lastOrNull { it.start <= at }
        return if (covering != null && covering.value in values) (at - covering.start).toDouble() else 0.0
    }

    private fun overlap(a1: Long, b1: Long, a2: Long, b2: Long): Long = maxOf(0L, minOf(b1, b2) - maxOf(a1, a2))

    companion object {
        /** See [TimeRange.resolve]. */
        fun resolve(range: TimeRange, offset: Duration?, now: Long, zone: ZoneId): Pair<Long, Long> = TimeRange.resolve(range, offset, now, zone)

        /** Local-time buckets covering [from, to): aligned starts, the first may start before [from]. */
        fun buckets(from: Long, to: Long, bucket: Bucket, zone: ZoneId): List<Pair<Long, Long>> {
            if (to <= from) return emptyList()
            var start: ZonedDateTime = Instant.ofEpochMilli(from).atZone(zone).let {
                when (bucket) {
                    Bucket.MINUTE -> it.truncatedTo(ChronoUnit.MINUTES)
                    Bucket.HALF_HOUR -> it.truncatedTo(ChronoUnit.HOURS).plusMinutes(if (it.minute >= 30) 30 else 0)
                    Bucket.HOUR -> it.truncatedTo(ChronoUnit.HOURS)
                    Bucket.DAY -> it.toLocalDate().atStartOfDay(zone)
                }
            }
            val out = mutableListOf<Pair<Long, Long>>()
            while (start.toInstant().toEpochMilli() < to) {
                val end = when (bucket) {
                    Bucket.MINUTE -> start.plusMinutes(1)
                    Bucket.HALF_HOUR -> start.plusMinutes(30)
                    Bucket.HOUR -> start.plusHours(1)
                    Bucket.DAY -> start.toLocalDate().plusDays(1).atStartOfDay(zone)
                }
                out += start.toInstant().toEpochMilli() to end.toInstant().toEpochMilli()
                start = end
            }
            return out
        }
    }
}
