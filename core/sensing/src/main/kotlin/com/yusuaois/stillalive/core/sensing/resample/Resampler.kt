package com.yusuaois.stillalive.core.sensing.resample

import com.yusuaois.stillalive.core.model.data.MotionFrames
import com.yusuaois.stillalive.core.sensing.source.SensorBatch
import com.yusuaois.stillalive.core.sensing.source.SensorChannel
import kotlin.math.ceil

/**
 * Linearly interpolates raw acc (and gyro) samples onto the 50 Hz grid at epoch multiples of 20 ms once both channels
 * bracket a grid point; never across gaps > [maxGapMs]. Falls back to acc-only frames when the gyroscope stalls for
 * [gyroStallMs]. Not thread-safe; owned by the sensing pipeline.
 */
class Resampler(
    private val gyroExpected: Boolean,
    private val maxGapMs: Double = 100.0,
    private val gyroStallMs: Double = 2_000.0,
) {
    private class Channel {
        var t = DoubleArray(256)
        var v = FloatArray(256 * 3)
        var size = 0

        fun add(time: Double, x: Float, y: Float, z: Float) {
            if (size > 0 && time <= t[size - 1]) return
            if (size == t.size) {
                t = t.copyOf(size * 2)
                v = v.copyOf(size * 6)
            }
            t[size] = time
            v[size * 3] = x; v[size * 3 + 1] = y; v[size * 3 + 2] = z
            size++
        }

        /** Drops samples that are no longer needed for grid points >= [time] (keeps one sample before it). */
        fun dropBefore(time: Double) {
            var first = 0
            while (first + 1 < size && t[first + 1] <= time) first++
            if (first == 0) return
            System.arraycopy(t, first, t, 0, size - first)
            System.arraycopy(v, first * 3, v, 0, (size - first) * 3)
            size -= first
        }

        val last: Double get() = t[size - 1]
    }

    private val acc = Channel()
    private val gyro = Channel()
    private var gyroActive = gyroExpected
    private var next: Long? = null

    fun push(batch: SensorBatch.RawMotion): List<MotionFrames> {
        val channel = if (batch.channel == SensorChannel.ACC) acc else gyro
        for (i in batch.tNanos.indices) {
            channel.add(batch.anchor.toEpochMs(batch.tNanos[i]), batch.xyz[i * 3], batch.xyz[i * 3 + 1], batch.xyz[i * 3 + 2])
        }
        if (batch.channel == SensorChannel.GYRO && gyroExpected) gyroActive = true
        return drain()
    }

    private fun drain(): List<MotionFrames> {
        if (acc.size < 2) return emptyList()
        if (gyroActive && (gyro.size == 0 || acc.last - gyro.last > gyroStallMs)) {
            if (gyro.size == 0 && acc.last - acc.t[0] <= gyroStallMs) return emptyList()
            gyroActive = false
        }
        var grid = next ?: gridAtOrAfter(acc.t[0])
        val out = mutableListOf<MotionFrames>()
        val accBuf = ArrayList<Float>()
        val gyroBuf = ArrayList<Float>()
        var blockStart = grid
        var count = 0

        fun flush() {
            if (count > 0) {
                out += MotionFrames(blockStart, count, accBuf.toFloatArray(), if (gyroActive) gyroBuf.toFloatArray() else null)
            }
            accBuf.clear(); gyroBuf.clear(); count = 0
        }

        while (true) {
            val g = grid.toDouble()
            val ai = bracket(acc, g) ?: break
            if (ai == GAP) {
                flush()
                grid = gridAtOrAfter(firstAfter(acc, g))
                blockStart = grid
                continue
            }
            var gi = -1
            if (gyroActive) {
                val b = bracket(gyro, g) ?: break
                if (b == GAP) {
                    flush()
                    grid = gridAtOrAfter(firstAfter(gyro, g))
                    blockStart = grid
                    continue
                }
                gi = b
            }
            interpolate(acc, ai, g, accBuf)
            if (gyroActive) interpolate(gyro, gi, g, gyroBuf)
            count++
            grid += MotionFrames.PERIOD_MS
        }
        flush()
        next = grid
        acc.dropBefore(grid.toDouble())
        gyro.dropBefore(grid.toDouble())
        return out
    }

    /** Index i with t[i] <= g < t[i+1] (or g == t[i+1] at the end), [GAP] across a gap, null if data is missing. */
    private fun bracket(ch: Channel, g: Double): Int? {
        if (ch.size < 2 || g > ch.last) return null
        if (g < ch.t[0]) return GAP
        var i = 0
        while (i + 1 < ch.size && ch.t[i + 1] < g) i++
        if (i + 1 >= ch.size) return if (ch.t[i] == g) i - 1 else null
        return if (ch.t[i + 1] - ch.t[i] > maxGapMs) GAP else i
    }

    private fun firstAfter(ch: Channel, g: Double): Double {
        for (i in 0 until ch.size) if (ch.t[i] >= g) {
            return if (i > 0 && ch.t[i] - ch.t[i - 1] > maxGapMs) ch.t[i] else ch.t[i]
        }
        return ch.last
    }

    private fun interpolate(ch: Channel, i: Int, g: Double, out: ArrayList<Float>) {
        val t0 = ch.t[i]
        val t1 = ch.t[i + 1]
        val w = if (t1 == t0) 0.0 else (g - t0) / (t1 - t0)
        for (axis in 0..2) {
            val a = ch.v[i * 3 + axis]
            val b = ch.v[(i + 1) * 3 + axis]
            out += (a + (b - a) * w).toFloat()
        }
    }

    private fun gridAtOrAfter(time: Double): Long =
        (ceil(time / MotionFrames.PERIOD_MS) * MotionFrames.PERIOD_MS).toLong()

    private companion object {
        const val GAP = -1
    }
}
