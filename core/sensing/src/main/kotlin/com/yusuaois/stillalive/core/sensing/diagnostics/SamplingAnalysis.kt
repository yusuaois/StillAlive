package com.yusuaois.stillalive.core.sensing.diagnostics

import kotlinx.serialization.Serializable

/**
 * Sampling quality of one motion sensor: rate, timestamp jitter, [gaps] (intervals > 3× median), non-increasing
 * timestamps and delivery delay (arrival in the app − sensor timestamp). Times in ms, rates in Hz.
 */
@Serializable
data class SamplingStats(
    val samples: Int,
    val durationS: Double,
    val meanRateHz: Double,
    val intervalMeanMs: Double,
    val intervalStdMs: Double,
    val intervalP50Ms: Double,
    val intervalP95Ms: Double,
    val intervalP99Ms: Double,
    val intervalMaxMs: Double,
    val gaps: Int,
    val nonIncreasing: Int,
    val monotonic: Boolean,
    val deliveryDelayP50Ms: Double?,
    val deliveryDelayP95Ms: Double?,
    val deliveryDelayMaxMs: Double?,
)

/** Computes [SamplingStats] from sensor and arrival timestamps. */
object SamplingAnalysis {

    /**
     * Analyses sensor timestamps [eventNanos] in arrival order and optional [arrivalNanos], both
     * `elapsedRealtimeNanos`. Returns null for fewer than two samples.
     */
    fun analyze(eventNanos: LongArray, arrivalNanos: LongArray? = null): SamplingStats? {
        val n = eventNanos.size
        if (n < 2) return null
        require(arrivalNanos == null || arrivalNanos.size == n) { "one arrival time per event" }
        val intervals = DoubleArray(n - 1) { (eventNanos[it + 1] - eventNanos[it]) / 1e6 }
        val nonIncreasing = intervals.count { it <= 0.0 }
        val sorted = intervals.sortedArray()
        val median = Stats.percentile(sorted, 50.0)
        val durationS = (eventNanos.max() - eventNanos.min()) / 1e9
        val delays = arrivalNanos?.let { a -> DoubleArray(n) { (a[it] - eventNanos[it]) / 1e6 }.sortedArray() }
        return SamplingStats(
            samples = n,
            durationS = Stats.round(durationS),
            meanRateHz = Stats.round(if (durationS > 0) (n - 1) / durationS else Double.NaN, 2),
            intervalMeanMs = Stats.round(Stats.mean(intervals)),
            intervalStdMs = Stats.round(Stats.std(intervals)),
            intervalP50Ms = Stats.round(median),
            intervalP95Ms = Stats.round(Stats.percentile(sorted, 95.0)),
            intervalP99Ms = Stats.round(Stats.percentile(sorted, 99.0)),
            intervalMaxMs = Stats.round(sorted.last()),
            gaps = if (median > 0) intervals.count { it > 3 * median } else 0,
            nonIncreasing = nonIncreasing,
            monotonic = nonIncreasing == 0,
            deliveryDelayP50Ms = delays?.let { Stats.round(Stats.percentile(it, 50.0), 1) },
            deliveryDelayP95Ms = delays?.let { Stats.round(Stats.percentile(it, 95.0), 1) },
            deliveryDelayMaxMs = delays?.let { Stats.round(it.last(), 1) },
        )
    }
}
