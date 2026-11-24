package com.yusuaois.stillalive.core.ml.window

import com.yusuaois.stillalive.core.ml.features.FeatureSpec
import com.yusuaois.stillalive.core.model.data.MotionFrames

/** One window of 128 frames (2.56 s); [end] is the exclusive end time and serves as the window timestamp. */
class MotionWindow(
    val start: Long,
    val end: Long,
    val acc: DoubleArray,
    val gyro: DoubleArray?,
)

/**
 * Cuts a continuous 50 Hz frame stream into windows of 128 frames with hop 64, as in UCI HAR. A batch that does not
 * continue exactly where the previous one ended (gap, jump) restarts windowing; so does [reset].
 */
class Windower(
    private val window: Int = FeatureSpec.WINDOW,
    private val hop: Int = FeatureSpec.HOP,
) {
    private val acc = FloatArray(window * 3)
    private val gyro = FloatArray(window * 3)
    private var filled = 0
    private var hasGyro: Boolean? = null
    private var nextExpected: Long? = null
    private var bufferStart = 0L

    fun reset() {
        filled = 0
        hasGyro = null
        nextExpected = null
    }

    /** Appends frames and returns the windows completed by them (possibly none). */
    fun push(frames: MotionFrames): List<MotionWindow> {
        if (frames.count == 0) return emptyList()
        val withGyro = frames.gyro != null
        if (nextExpected != frames.t0 || hasGyro != withGyro) reset()
        hasGyro = withGyro
        val out = mutableListOf<MotionWindow>()
        for (i in 0 until frames.count) {
            if (filled == 0) bufferStart = frames.timeOf(i)
            System.arraycopy(frames.acc, i * 3, acc, filled * 3, 3)
            frames.gyro?.let { System.arraycopy(it, i * 3, gyro, filled * 3, 3) }
            filled++
            if (filled == window) {
                out += MotionWindow(
                    start = bufferStart,
                    end = bufferStart + window * MotionFrames.PERIOD_MS,
                    acc = DoubleArray(window * 3) { acc[it].toDouble() },
                    gyro = if (withGyro) DoubleArray(window * 3) { gyro[it].toDouble() } else null,
                )
                val keep = window - hop
                System.arraycopy(acc, hop * 3, acc, 0, keep * 3)
                System.arraycopy(gyro, hop * 3, gyro, 0, keep * 3)
                filled = keep
                bufferStart += hop * MotionFrames.PERIOD_MS
            }
        }
        nextExpected = frames.end
        return out
    }
}
