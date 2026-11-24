package com.yusuaois.stillalive.core.ml.features

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/** Numeric helpers with NumPy-compatible definitions (population std, linear percentiles). */
internal object Numerics {

    fun mean(x: DoubleArray): Double {
        var s = 0.0
        for (v in x) s += v
        return s / x.size
    }

    /** Population standard deviation (ddof = 0), like `numpy.std`. */
    fun std(x: DoubleArray): Double {
        val m = mean(x)
        var s = 0.0
        for (v in x) {
            val d = v - m
            s += d * d
        }
        return sqrt(s / x.size)
    }

    /** Percentile of an ascending-sorted array with NumPy's default "linear" method (including its `_lerp`). */
    fun percentileSorted(sorted: DoubleArray, q: Double): Double {
        val virtual = (q / 100.0) * (sorted.size - 1)
        val lower = floor(virtual).toInt().coerceIn(0, sorted.size - 1)
        val upper = (lower + 1).coerceAtMost(sorted.size - 1)
        val t = virtual - lower
        val a = sorted[lower]
        val b = sorted[upper]
        val diff = b - a
        return if (t >= 0.5) b - diff * (1 - t) else a + diff * t
    }
}

/** Power spectrum |rfft(x)|^2 for a fixed length, by direct DFT with exact cos/sin tables (bins 0..n/2). */
internal class PowerSpectrum(private val n: Int) {
    private val cosTable = DoubleArray(n) { cos(2.0 * PI * it / n) }
    private val sinTable = DoubleArray(n) { sin(2.0 * PI * it / n) }

    fun compute(x: DoubleArray): DoubleArray {
        require(x.size == n)
        val bins = n / 2 + 1
        val power = DoubleArray(bins)
        for (k in 0 until bins) {
            var re = 0.0
            var im = 0.0
            for (j in 0 until n) {
                val index = (k * j) % n
                re += x[j] * cosTable[index]
                im -= x[j] * sinTable[index]
            }
            power[k] = re * re + im * im
        }
        return power
    }
}
