package com.yusuaois.stillalive.core.model.data

/**
 * A batch of raw motion frames on the 50 Hz grid; frame `i` is at `t0 + i * PERIOD_MS` (epoch ms). [acc] (m/s²) and
 * [gyro] (rad/s) hold interleaved x, y, z; [gyro] is null when the source has no gyroscope.
 */
class MotionFrames(
    val t0: Long,
    val count: Int,
    val acc: FloatArray,
    val gyro: FloatArray?,
) {
    init {
        require(count >= 0 && acc.size == count * 3) { "acc must hold 3 values per frame" }
        require(gyro == null || gyro.size == count * 3) { "gyro must hold 3 values per frame" }
    }

    val end: Long get() = t0 + count * PERIOD_MS

    fun timeOf(frame: Int): Long = t0 + frame * PERIOD_MS

    companion object {
        const val SAMPLE_RATE_HZ = 50
        const val PERIOD_MS = 20L
    }
}
