package com.yusuaois.stillalive.core.sensing.steps

import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Software step detection, ported from `ml/stillalive_ml/steps.py`: peaks of the smoothed acceleration magnitude
 * above a 1 s moving baseline count as steps once [CONFIRM_STEPS] follow within [MAX_INTERVAL_MS] of each other.
 * Not thread-safe; [reset] at every gap in the signal.
 */
class StepDetector {
    private val alpha = 1.0 - exp(-(FRAME_MS / 1000.0) / BASELINE_TAU_S)
    private var baseline: Double? = null
    private val window = DoubleArray(SMOOTH_SAMPLES)
    private var windowSize = 0
    private var windowNext = 0
    private var prev2: Double? = null
    private var prev1: Double? = null
    private var prev1T = 0L
    private var lastCandidate: Long? = null
    private val pending = ArrayList<Long>()
    private var confirmed = false

    fun reset() {
        baseline = null
        windowSize = 0
        windowNext = 0
        prev2 = null
        prev1 = null
        prev1T = 0
        lastCandidate = null
        pending.clear()
        confirmed = false
    }

    /** Feeds one frame (epoch ms, m/s²); returns the step times this frame confirmed (often none). */
    fun push(t: Long, ax: Double, ay: Double, az: Double): List<Long> {
        val m = sqrt(ax * ax + ay * ay + az * az)
        val b = (baseline ?: m).let { it + alpha * (m - it) }
        baseline = b
        val d = m - b
        window[windowNext] = d
        windowNext = (windowNext + 1) % SMOOTH_SAMPLES
        if (windowSize < SMOOTH_SAMPLES) windowSize++
        var sum = 0.0
        val first = if (windowSize < SMOOTH_SAMPLES) 0 else windowNext
        for (k in 0 until windowSize) sum += window[(first + k) % SMOOTH_SAMPLES]
        val s = sum / windowSize
        var steps: List<Long> = emptyList()
        val p2 = prev2
        val p1 = prev1
        if (p2 != null && p1 != null && p1 > p2 && p1 >= s && p1 > THRESHOLD) steps = candidate(prev1T)
        prev2 = p1
        prev1 = s
        prev1T = t
        return steps
    }

    private fun candidate(t: Long): List<Long> {
        val last = lastCandidate
        if (last != null && t - last < MIN_INTERVAL_MS) return emptyList()
        lastCandidate = t
        if (last == null || t - last > MAX_INTERVAL_MS) {
            pending.clear()
            pending += t
            confirmed = false
            return emptyList()
        }
        if (confirmed) return listOf(t)
        pending += t
        if (pending.size >= CONFIRM_STEPS) {
            confirmed = true
            return pending.toList().also { pending.clear() }
        }
        return emptyList()
    }

    companion object {
        const val FRAME_MS = 20L
        const val BASELINE_TAU_S = 1.0
        const val SMOOTH_SAMPLES = 5
        /** m/s² above the baseline. */
        const val THRESHOLD = 1.0
        const val MIN_INTERVAL_MS = 300L
        const val MAX_INTERVAL_MS = 1_200L
        const val CONFIRM_STEPS = 4
    }
}
