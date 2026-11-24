package com.yusuaois.stillalive.core.sensing.diagnostics

import kotlin.math.floor
import kotlin.math.sqrt

/** Small statistics helpers of the device diagnostics; percentiles interpolate linearly like NumPy's default. */
internal object Stats {

    fun percentile(sorted: DoubleArray, p: Double): Double {
        require(sorted.isNotEmpty()) { "percentile of an empty array" }
        if (sorted.size == 1) return sorted[0]
        val rank = p / 100.0 * (sorted.size - 1)
        val lo = floor(rank).toInt().coerceIn(0, sorted.size - 1)
        val hi = minOf(lo + 1, sorted.size - 1)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (rank - lo)
    }

    fun mean(values: DoubleArray): Double = if (values.isEmpty()) Double.NaN else values.sum() / values.size

    /** Population standard deviation (ddof = 0). */
    fun std(values: DoubleArray): Double {
        if (values.isEmpty()) return Double.NaN
        val m = mean(values)
        return sqrt(values.sumOf { (it - m) * (it - m) } / values.size)
    }

    fun round(value: Double, digits: Int = 3): Double {
        if (value.isNaN() || value.isInfinite()) return value
        val f = Math.pow(10.0, digits.toDouble())
        return Math.round(value * f) / f
    }
}
