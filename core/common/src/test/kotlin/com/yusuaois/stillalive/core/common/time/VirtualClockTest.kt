package com.yusuaois.stillalive.core.common.time

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class VirtualClockTest {

    private val berlin = ZoneId.of("Europe/Berlin")

    private fun local(text: String): Long = LocalDateTime.parse(text).atZone(berlin).toInstant().toEpochMilli()

    @Test
    fun `awaitUntil resumes only when virtual time reaches the deadline`() = runTest {
        val clock = VirtualClock(local("2026-11-21T08:30:00"), berlin)
        var resumedAt: Long? = null
        backgroundScope.launch {
            clock.awaitUntil(local("2026-11-21T09:15:00"))
            resumedAt = clock.now()
        }
        runCurrent()
        assertThat(resumedAt).isNull()

        clock.advanceTo(local("2026-11-21T09:14:59"))
        runCurrent()
        assertThat(resumedAt).isNull()

        clock.advanceTo(local("2026-11-21T09:15:00"))
        runCurrent()
        assertThat(resumedAt).isEqualTo(local("2026-11-21T09:15:00"))
    }

    @Test
    fun `awaitUntil returns immediately for a past deadline`() = runTest {
        val clock = VirtualClock(local("2026-11-21T08:30:00"), berlin)
        clock.awaitUntil(local("2026-11-21T08:00:00"))
        assertThat(clock.now()).isEqualTo(local("2026-11-21T08:30:00"))
    }

    @Test
    fun `virtual time never goes backwards`() {
        val clock = VirtualClock(local("2026-11-21T08:30:00"), berlin)
        clock.advanceBy(30.seconds)
        assertFailsWith<IllegalArgumentException> { clock.advanceTo(local("2026-11-21T08:30:00")) }
        assertThat(clock.now()).isEqualTo(local("2026-11-21T08:30:30"))
    }

    @Test
    fun `ticks emit aligned boundaries in order, including ones skipped by a jump`() = runTest {
        val clock = VirtualClock(local("2026-11-21T10:02:00"), berlin)
        val ticks = mutableListOf<Long>()
        backgroundScope.launch { clock.ticks(5.minutes).collect { ticks += it } }
        runCurrent()
        assertThat(ticks).isEmpty()

        clock.advanceTo(local("2026-11-21T10:16:00"))
        runCurrent()
        assertThat(ticks).containsExactly(
            local("2026-11-21T10:05:00"),
            local("2026-11-21T10:10:00"),
            local("2026-11-21T10:15:00"),
        ).inOrder()
    }

    @Test
    fun `nowFlow publishes every advance`() = runTest {
        val clock = VirtualClock(local("2026-11-21T08:30:00"), berlin)
        clock.advanceBy(1.minutes)
        assertThat(clock.nowFlow.value).isEqualTo(local("2026-11-21T08:31:00"))
    }
}
