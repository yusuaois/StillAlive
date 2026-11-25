package com.yusuaois.stillalive.feature.safety

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class RoutineTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val today = LocalDate.of(2026, 11, 24)
    private fun ms(date: LocalDate, time: String) = date.atTime(LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()
    private val now = ms(today, "12:00")

    /** Builds signs every 10 min from 07:00 to 22:30 on working days; every third day a 2.5-hour silence from 13:00. */
    private fun history(days: Int, nap: Boolean = false): List<Long> = (1..days).map { today.minusDays(it.toLong()) }.filter { it.dayOfWeek.value <= 5 }.flatMap { d ->
        generateSequence(ms(d, "07:00")) { it + 10 * 60_000 }.takeWhile { it <= ms(d, "22:30") }
            .filterNot { d.dayOfMonth % 3 == 0 && it > ms(d, "13:00") && it < ms(d, "15:30") }
            .filterNot { nap && it > ms(d, "14:00") && it < ms(d, "17:00") }.toList()
    }

    private val default = LocalTime.parse("08:00") to LocalTime.parse("22:00")

    @Test
    fun `without history the default active hours apply and the minimum threshold`() {
        val r = Routine.learn(emptyList(), now, zone, default.first, default.second)
        assertThat(r.isActive(ms(today, "07:30"), zone)).isFalse()
        assertThat(r.isActive(ms(today, "08:00"), zone)).isTrue()
        assertThat(r.isActive(ms(today, "21:59"), zone)).isTrue()
        assertThat(r.isActive(ms(today, "22:00"), zone)).isFalse()
        assertThat(r.threshold(ms(today, "10:00"), zone, 7_200_000)).isEqualTo(7_200_000)
    }

    @Test
    fun `the learned routine replaces the default and the night is not a normal silence`() {
        val r = Routine.learn(history(21), now, zone, default.first, default.second)
        assertThat(r.days[0]).isEqualTo(15)
        assertThat(r.isActive(ms(today, "07:00"), zone)).isTrue()
        assertThat(r.isActive(ms(today, "23:00"), zone)).isFalse()
        assertThat(r.activeHours(0)).isEqualTo(LocalTime.parse("07:00") to LocalTime.parse("22:30"))
        assertThat(r.threshold(ms(today, "14:00"), zone, 7_200_000)).isAtLeast(2 * 3_600_000L + 20 * 60_000)
        assertThat(r.threshold(ms(today, "09:00"), zone, 7_200_000)).isEqualTo(7_200_000)
        assertThat(r.threshold(ms(today, "22:00"), zone, 7_200_000)).isLessThan(4 * 3_600_000L)
    }

    @Test
    fun `a quiet time that comes back every day stays watched with a longer threshold`() {
        val r = Routine.learn(history(21, nap = true), now, zone, default.first, default.second)
        assertThat(r.isActive(ms(today, "15:00"), zone)).isTrue()
        assertThat(r.threshold(ms(today, "15:00"), zone, 7_200_000)).isAtLeast(2 * 3_600_000L + 30 * 60_000)
        assertThat(r.threshold(ms(today, "09:00"), zone, 7_200_000)).isEqualTo(7_200_000)
    }

    @Test
    fun `weekends are learned separately`() {
        val r = Routine.learn(history(21), now, zone, default.first, default.second)
        val saturday = LocalDate.of(2026, 11, 28)
        assertThat(r.days[1]).isEqualTo(0)
        assertThat(r.isActive(ms(saturday, "07:30"), zone)).isFalse()
        assertThat(r.isActive(ms(saturday, "09:00"), zone)).isTrue()
    }
}
