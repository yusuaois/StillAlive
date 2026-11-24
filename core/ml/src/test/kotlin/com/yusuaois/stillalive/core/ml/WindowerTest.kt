package com.yusuaois.stillalive.core.ml

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.ml.window.Windower
import com.yusuaois.stillalive.core.model.data.MotionFrames
import org.junit.Test

class WindowerTest {

    /** Frames whose acc x value equals the global frame index, so windows can be checked exactly. */
    private fun frames(firstIndex: Int, count: Int, t0: Long = firstIndex * 20L, gyro: Boolean = true) = MotionFrames(
        t0 = t0,
        count = count,
        acc = FloatArray(count * 3) { if (it % 3 == 0) (firstIndex + it / 3).toFloat() else 0f },
        gyro = if (gyro) FloatArray(count * 3) else null,
    )

    @Test
    fun `windows of 128 frames with hop 64 across batch boundaries`() {
        val w = Windower()
        val out = listOf(frames(0, 100), frames(100, 100), frames(200, 56)).flatMap(w::push)
        assertThat(out.map { it.start }).containsExactly(0L, 1280L, 2560L).inOrder()
        assertThat(out.map { it.end - it.start }.toSet()).containsExactly(2560L)
        assertThat(out[1].acc[0]).isEqualTo(64.0)
        assertThat(out[1].acc[127 * 3]).isEqualTo(191.0)
    }

    @Test
    fun `a gap restarts windowing`() {
        val w = Windower()
        val first = w.push(frames(0, 100))
        val afterGap = w.push(frames(100, 128, t0 = 100 * 20L + 5_000))
        assertThat(first).isEmpty()
        assertThat(afterGap).hasSize(1)
        assertThat(afterGap.single().start).isEqualTo(100 * 20L + 5_000)
    }

    @Test
    fun `losing the gyroscope restarts windowing and produces acc-only windows`() {
        val w = Windower()
        w.push(frames(0, 100))
        val out = w.push(frames(100, 128, gyro = false))
        assertThat(out.single().gyro).isNull()
    }
}
