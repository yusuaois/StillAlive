package com.yusuaois.stillalive.core.common.time

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class AlignedTicksTest {

    private val berlin = ZoneId.of("Europe/Berlin")

    private fun local(text: String): Long = LocalDateTime.parse(text).atZone(berlin).toInstant().toEpochMilli()

    @Test
    fun `next boundary is aligned to the period`() {
        assertThat(nextAlignedBoundary(local("2026-11-21T10:02:13"), 5.minutes, berlin)).isEqualTo(local("2026-11-21T10:05:00"))
    }

    @Test
    fun `a time exactly on a boundary yields the following boundary`() {
        assertThat(nextAlignedBoundary(local("2026-11-21T10:05:00"), 5.minutes, berlin)).isEqualTo(local("2026-11-21T10:10:00"))
    }

    @Test
    fun `local midnight is always a boundary, even for periods that do not divide the day`() {
        assertThat(nextAlignedBoundary(local("2026-11-21T23:58:00"), 5.minutes, berlin)).isEqualTo(local("2026-11-22T00:00:00"))
        assertThat(nextAlignedBoundary(local("2026-11-21T23:58:00"), 7.minutes, berlin)).isEqualTo(local("2026-11-22T00:00:00"))
    }

    @Test
    fun `hourly ticks follow local hours on the 25-hour day when DST ends`() {
        assertThat(boundariesOfLocalDay(LocalDate.parse("2026-10-25"), 1.hours)).hasSize(25)
    }

    @Test
    fun `hourly ticks follow local hours on the 23-hour day when DST starts`() {
        assertThat(boundariesOfLocalDay(LocalDate.parse("2026-03-29"), 1.hours)).hasSize(23)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a non-positive period is rejected`() {
        nextAlignedBoundary(0, Duration.ZERO, berlin)
    }

    /** Boundaries after the local midnight of [date] up to and including the next local midnight. */
    private fun boundariesOfLocalDay(date: LocalDate, period: Duration): List<Long> {
        val start = date.atStartOfDay(berlin).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(berlin).toInstant().toEpochMilli()
        val result = mutableListOf<Long>()
        var t = start
        while (t < end) {
            t = nextAlignedBoundary(t, period, berlin)
            result += t
        }
        return result
    }
}
