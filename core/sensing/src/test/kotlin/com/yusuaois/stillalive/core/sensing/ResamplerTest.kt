package com.yusuaois.stillalive.core.sensing

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.yusuaois.stillalive.core.model.data.MotionFrames
import com.yusuaois.stillalive.core.sensing.resample.Resampler
import com.yusuaois.stillalive.core.sensing.source.SensorBatch
import com.yusuaois.stillalive.core.sensing.source.SensorChannel
import com.yusuaois.stillalive.core.sensing.source.TimeAnchor
import org.junit.Test
import kotlin.random.Random

class ResamplerTest {

    private val anchor = TimeAnchor(epochMs = 1_000_000, elapsedNanos = 5_000_000_000)

    /** Linear signal: x = 2t + 1, y = −t, z = 9.81 (t in epoch ms relative to the anchor). */
    private fun batch(channel: SensorChannel, timesMs: List<Double>): SensorBatch.RawMotion {
        val nanos = LongArray(timesMs.size) { anchor.elapsedNanos + (timesMs[it] * 1_000_000).toLong() }
        val xyz = FloatArray(timesMs.size * 3) {
            val t = timesMs[it / 3]
            when (it % 3) { 0 -> (2 * t + 1).toFloat(); 1 -> (-t).toFloat(); else -> 9.81f }
        }
        return SensorBatch.RawMotion(channel, nanos, xyz, anchor)
    }

    private fun jittered(fromMs: Double, toMs: Double, seed: Int): List<Double> {
        val rnd = Random(seed)
        val out = mutableListOf<Double>()
        var t = fromMs
        while (t < toMs) {
            out += t
            t += 20 + rnd.nextDouble(-6.0, 6.0)
        }
        return out
    }

    @Test
    fun `jittered samples land exactly on the 20 ms epoch grid`() {
        val r = Resampler(gyroExpected = false)
        val frames = r.push(batch(SensorChannel.ACC, jittered(3.0, 1_000.0, seed = 1)))
        assertThat(frames).hasSize(1)
        val f = frames.single()
        assertThat(f.t0 % MotionFrames.PERIOD_MS).isEqualTo(0)
        assertThat(f.gyro).isNull()
        for (i in 0 until f.count) {
            val t = (f.timeOf(i) - anchor.epochMs).toDouble()
            assertThat(f.acc[i * 3].toDouble()).isWithin(1e-3).of(2 * t + 1)
            assertThat(f.acc[i * 3 + 1].toDouble()).isWithin(1e-3).of(-t)
        }
    }

    @Test
    fun `consecutive batches continue the grid without duplicates`() {
        val r = Resampler(gyroExpected = false)
        val times = jittered(0.0, 2_000.0, seed = 2)
        val a = r.push(batch(SensorChannel.ACC, times.take(40)))
        val b = r.push(batch(SensorChannel.ACC, times.drop(40)))
        assertThat(b.first().t0).isEqualTo(a.last().end)
    }

    @Test
    fun `a gap is never interpolated across`() {
        val r = Resampler(gyroExpected = false)
        val before = (0..20).map { it * 20.0 + 1 }
        val after = (0..20).map { 800.0 + it * 20.0 + 1 }
        val frames = r.push(batch(SensorChannel.ACC, before + after))
        assertThat(frames).hasSize(2)
        assertThat(frames[0].end - anchor.epochMs).isAtMost(420)
        assertThat(frames[1].t0 - anchor.epochMs).isAtLeast(800)
    }

    @Test
    fun `acc and gyro from separate batches are aligned on the same grid`() {
        val r = Resampler(gyroExpected = true)
        val accTimes = jittered(0.0, 1_000.0, seed = 3)
        val gyroTimes = jittered(1.0, 1_000.0, seed = 4)
        val first = r.push(batch(SensorChannel.ACC, accTimes))
        assertThat(first).isEmpty()
        val frames = r.push(batch(SensorChannel.GYRO, gyroTimes))
        val f = frames.single()
        assertThat(f.gyro).isNotNull()
        val t = (f.timeOf(5) - anchor.epochMs).toDouble()
        assertThat(f.gyro!![15].toDouble()).isWithin(1e-3).of(2 * t + 1)
    }

    @Test
    fun `interleaved chunks of offset sensors give a contiguous grid`() {
        for (phase in listOf(0, 7, 13, 24)) {
            val r = Resampler(gyroExpected = true)
            val acc = (0 until 1_000).map { 0.7 + it * 20.0 }
            val gyro = (0 until 1_000).map { 0.7 + 10.3 + it * 20.0 }
            val out = mutableListOf<MotionFrames>()
            var a = 0
            var g = 0
            while (a < 975 && g < 975 - phase) {
                out += r.push(batch(SensorChannel.ACC, acc.subList(a, a + 25))).also { a += 25 }
                val n = if (g == 0) 25 + phase else 25
                out += r.push(batch(SensorChannel.GYRO, gyro.subList(g, g + n))).also { g += n }
            }
            val times = out.flatMap { f -> (0 until f.count).map(f::timeOf) }
            val steps = times.zipWithNext { x, y -> y - x }.toSet()
            assertWithMessage("grid steps with phase $phase").that(steps).containsExactly(MotionFrames.PERIOD_MS)
            assertThat(out.all { it.gyro != null }).isTrue()
        }
    }

    @Test
    fun `a stalled gyroscope degrades to acc-only frames`() {
        val r = Resampler(gyroExpected = true, gyroStallMs = 500.0)
        r.push(batch(SensorChannel.GYRO, jittered(0.0, 200.0, seed = 5)))
        val frames = r.push(batch(SensorChannel.ACC, jittered(0.0, 3_000.0, seed = 6)))
        assertThat(frames.last().gyro).isNull()
    }
}
