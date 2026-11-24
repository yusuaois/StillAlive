package com.yusuaois.stillalive.core.ml.features

import com.yusuaois.stillalive.core.ml.features.FeatureSpec.EPS_POWER
import com.yusuaois.stillalive.core.ml.features.FeatureSpec.EPS_STD
import com.yusuaois.stillalive.core.ml.features.FeatureSpec.SAMPLE_RATE_HZ
import com.yusuaois.stillalive.core.ml.features.FeatureSpec.WINDOW
import com.yusuaois.stillalive.core.ml.features.Numerics.mean
import com.yusuaois.stillalive.core.ml.features.Numerics.percentileSorted
import com.yusuaois.stillalive.core.ml.features.Numerics.std
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.sqrt

/**
 * Kotlin port of `ml/stillalive_ml/features.py` (feature spec v1): one window of 128 interleaved x, y, z frames,
 * acceleration in m/s² and optional angular velocity in rad/s, to 45 features with gyro or 38 without.
 * Not thread-safe (reuses buffers); use one instance per pipeline.
 */
class FeatureExtractor {

    private val hann = DoubleArray(WINDOW) { 0.5 - 0.5 * cos(2.0 * PI * it / (WINDOW - 1)) }
    private val spectrum = PowerSpectrum(WINDOW)

    fun extract(acc: DoubleArray, gyro: DoubleArray? = null): DoubleArray {
        require(acc.size == WINDOW * 3) { "acc must hold $WINDOW frames x 3 axes" }
        require(gyro == null || gyro.size == WINDOW * 3) { "gyro must hold $WINDOW frames x 3 axes" }
        val out = DoubleArray(if (gyro == null) FeatureSpec.ACC_FEATURES.size else FeatureSpec.FULL.size)
        var o = 0

        val ax = axis(acc, 0)
        val ay = axis(acc, 1)
        val az = axis(acc, 2)
        val m = DoubleArray(WINDOW) { sqrt(ax[it] * ax[it] + ay[it] * ay[it] + az[it] * az[it]) }
        val mSorted = m.sortedArray()
        val p10 = percentileSorted(mSorted, 10.0)
        val p25 = percentileSorted(mSorted, 25.0)
        val p50 = percentileSorted(mSorted, 50.0)
        val p75 = percentileSorted(mSorted, 75.0)
        val p90 = percentileSorted(mSorted, 90.0)
        out[o++] = mean(m); out[o++] = std(m); out[o++] = mSorted.first(); out[o++] = mSorted.last()
        out[o++] = p10; out[o++] = p25; out[o++] = p50; out[o++] = p75; out[o++] = p90; out[o++] = p75 - p25

        val gx = mean(ax)
        val gy = mean(ay)
        val gz = mean(az)
        val gNorm = sqrt(gx * gx + gy * gy + gz * gz)
        val usable = gNorm >= EPS_STD
        out[o++] = if (usable) gx / gNorm else 0.0
        out[o++] = if (usable) gy / gNorm else 0.0
        out[o++] = if (usable) gz / gNorm else 0.0
        out[o++] = atan2(-gx, sqrt(gy * gy + gz * gz))
        out[o++] = atan2(gy, gz)
        out[o++] = gNorm

        val dx = DoubleArray(WINDOW) { ax[it] - gx }
        val dy = DoubleArray(WINDOW) { ay[it] - gy }
        val dz = DoubleArray(WINDOW) { az[it] - gz }
        val dm = DoubleArray(WINDOW) { sqrt(dx[it] * dx[it] + dy[it] * dy[it] + dz[it] * dz[it]) }
        out[o++] = mean(dm); out[o++] = std(dm); out[o++] = dm.max()
        out[o++] = std(dx); out[o++] = std(dy); out[o++] = std(dz)
        out[o++] = mean(DoubleArray(WINDOW) { abs(dx[it]) + abs(dy[it]) + abs(dz[it]) })

        val jerk = DoubleArray(WINDOW - 1) { (m[it + 1] - m[it]) * SAMPLE_RATE_HZ }
        out[o++] = mean(DoubleArray(jerk.size) { abs(jerk[it]) })
        out[o++] = std(jerk)

        out[o++] = correlation(ax, ay); out[o++] = correlation(ax, az); out[o++] = correlation(ay, az)

        val mMean = mean(m)
        val centred = DoubleArray(WINDOW) { m[it] - mMean }
        val power = spectrum.compute(DoubleArray(WINDOW) { hann[it] * centred[it] })
        var total = 0.0
        for (k in 1 until power.size) total += power[k]
        if (total < EPS_POWER) {
            repeat(8) { out[o++] = 0.0 }
        } else {
            var kDom = 1
            for (k in 2 until power.size) if (power[k] > power[kDom]) kDom = k
            out[o++] = kDom * SAMPLE_RATE_HZ / WINDOW
            out[o++] = power[kDom] / total
            for (band in FeatureSpec.BANDS) {
                var s = 0.0
                for (k in band) s += power[k]
                out[o++] = s / total
            }
            var entropy = 0.0
            for (k in 1 until power.size) {
                val p = power[k] / total
                if (p > 0) entropy -= p * ln(p)
            }
            out[o++] = entropy / ln((power.size - 1).toDouble())
        }
        out[o++] = ln1p(total)

        var crossings = 0
        for (i in 1 until WINDOW) if ((centred[i] < 0) != (centred[i - 1] < 0)) crossings++
        out[o++] = crossings / (WINDOW / SAMPLE_RATE_HZ)

        if (gyro != null) {
            val wx = axis(gyro, 0)
            val wy = axis(gyro, 1)
            val wz = axis(gyro, 2)
            val w = DoubleArray(WINDOW) { sqrt(wx[it] * wx[it] + wy[it] * wy[it] + wz[it] * wz[it]) }
            val wSorted = w.sortedArray()
            out[o++] = mean(w); out[o++] = std(w); out[o++] = wSorted.last(); out[o++] = percentileSorted(wSorted, 90.0)
            out[o++] = std(wx); out[o++] = std(wy); out[o++] = std(wz)
        }
        check(o == out.size)
        return out
    }

    private fun axis(interleaved: DoubleArray, axis: Int) = DoubleArray(WINDOW) { interleaved[it * 3 + axis] }

    private fun correlation(a: DoubleArray, b: DoubleArray): Double {
        val sa = std(a)
        val sb = std(b)
        if (sa < EPS_STD || sb < EPS_STD) return 0.0
        val ma = mean(a)
        val mb = mean(b)
        var s = 0.0
        for (i in a.indices) s += (a[i] - ma) * (b[i] - mb)
        return (s / a.size) / (sa * sb)
    }
}
