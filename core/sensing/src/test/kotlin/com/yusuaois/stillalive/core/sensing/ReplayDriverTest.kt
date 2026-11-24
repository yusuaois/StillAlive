package com.yusuaois.stillalive.core.sensing

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.common.time.VirtualClock
import com.yusuaois.stillalive.core.model.data.MotionFrames
import com.yusuaois.stillalive.core.sensing.replay.ReplayDriver
import com.yusuaois.stillalive.core.sensing.replay.ReplaySpeed
import com.yusuaois.stillalive.core.sensing.replay.ScenarioComposer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class ReplayDriverTest {

    private val zone = ZoneId.of("Europe/Berlin")
    private val scenario = TestAssets.scenario("short_mix")
    private val composed = ScenarioComposer(TestAssets.library).compose(scenario)
    private val start = scenario.startEpochMs(LocalDate.of(2026, 11, 21), zone)

    @Test
    fun `60x replays 60 frames per 20 ms tick and advances the clock as a watermark`() = runTest {
        val clock = VirtualClock(start - 1, zone)
        val wall = FakeWallTime()
        val driver = ReplayDriver(composed, start, clock, wall, ReplaySpeed.X60)
        val blocks = mutableListOf<MotionFrames>()
        val clockAtDelivery = mutableListOf<Long>()
        val job = launch {
            driver.run { block ->
                clockAtDelivery += clock.now()
                blocks += block
                if (blocks.size == 10) driver.pause()
            }
        }
        driver.state.first { !it.playing }
        runCurrent()
        assertThat(blocks.map { it.count }.toSet()).containsExactly(60)
        assertThat(clockAtDelivery).isEqualTo(blocks.map { it.t0 })
        assertThat(clock.now()).isEqualTo(blocks.last().end)
        job.cancel()
    }

    @Test
    fun `unpaced replay runs to the end without sleeping`() = runTest {
        val clock = VirtualClock(start, zone)
        val wall = FakeWallTime()
        val driver = ReplayDriver(composed, start, clock, wall, ReplaySpeed.UNPACED)
        var frames = 0
        driver.run { frames += it.count }
        assertThat(frames).isEqualTo(composed.totalFrames)
        assertThat(wall.nanos).isEqualTo(0)
        assertThat(clock.now()).isEqualTo(driver.endEpochMs)
        assertThat(driver.state.value.finished).isTrue()
    }

    @Test
    fun `seeking fast-forwards through every frame and then resumes pacing`() = runTest {
        val clock = VirtualClock(start, zone)
        val wall = FakeWallTime()
        val driver = ReplayDriver(composed, start, clock, wall, ReplaySpeed.X1)
        val target = start + 5 * 60_000L
        driver.seekTo(target)
        var frames = 0
        val job = launch { driver.run { frames += it.count } }
        driver.state.first { it.fastForwardTo == null && it.virtualNow >= target }
        assertThat(frames).isEqualTo(5 * 60 * 50)
        assertThat(clock.now()).isEqualTo(target)
        job.cancel()
    }
}
