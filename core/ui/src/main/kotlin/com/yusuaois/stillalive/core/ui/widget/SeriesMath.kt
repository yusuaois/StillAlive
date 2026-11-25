package com.yusuaois.stillalive.core.ui.widget

import com.yusuaois.stillalive.core.model.query.BucketValue

/** Pure calculations for the derived lines of the `bar` and `line` presets. */
internal object SeriesMath {

    /**
     * Trailing moving average over [window] buckets: point i is the mean of buckets i−window+1..i. An empty bucket
     * counts as 0 (no steps in that half hour); the first points average over the buckets that exist so far.
     */
    fun movingAverage(values: List<Double?>, window: Int): List<Double?> {
        require(window >= 1)
        var sum = 0.0
        return values.mapIndexed { i, v ->
            sum += v ?: 0.0
            if (i >= window) sum -= values[i - window] ?: 0.0
            sum / minOf(i + 1, window)
        }
    }

    /**
     * Mean of the complete buckets that have a value — the running bucket (end after [now]) is left out, so today's
     * half-finished day does not pull the 7-day average down. Null if there is none.
     */
    fun completeMean(buckets: List<BucketValue>, now: Long): Double? =
        buckets.filter { it.end <= now && it.value != null }.map { it.value!! }.takeIf { it.isNotEmpty() }?.average()

    /** Position of time [t] on the bucket axis as a fractional index (bucket i spans i..i+1), or null if outside. */
    fun position(t: Long, buckets: List<BucketValue>): Float? {
        val i = buckets.indexOfFirst { t >= it.start && t < it.end }
        if (i < 0) return null
        val b = buckets[i]
        return i + (t - b.start).toFloat() / (b.end - b.start).toFloat()
    }
}
