package com.yusuaois.stillalive.core.common.time

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.time.ZoneId

/** Tests [SystemClock] against real time with short waits. */
class SystemClockTest {

    @Test
    fun `now follows the system clock`() {
        val clock = SystemClock()
        assertThat(clock.now()).isWithin(1_000).of(System.currentTimeMillis())
    }

    @Test
    fun `zone comes from the provider`() {
        val clock = SystemClock { ZoneId.of("Asia/Shanghai") }
        assertThat(clock.zone).isEqualTo(ZoneId.of("Asia/Shanghai"))
    }

    @Test
    fun `awaitUntil returns immediately for a past deadline`() = runBlocking {
        val clock = SystemClock()
        val start = System.nanoTime()
        clock.awaitUntil(clock.now() - 10_000)
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(200)
    }

    @Test
    fun `awaitUntil waits until the deadline`() = runBlocking {
        val clock = SystemClock()
        val deadline = clock.now() + 80
        clock.awaitUntil(deadline)
        assertThat(clock.now()).isAtLeast(deadline)
    }

    @Test
    fun `wall time source is monotonic`() = runBlocking {
        val wall = SystemWallTimeSource()
        val a = wall.elapsedNanos()
        wall.sleep(kotlin.time.Duration.parse("20ms"))
        assertThat(wall.elapsedNanos() - a).isAtLeast(15_000_000L)
    }
}
