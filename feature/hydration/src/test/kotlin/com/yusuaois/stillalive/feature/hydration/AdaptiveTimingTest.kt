package com.yusuaois.stillalive.feature.hydration

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.feature.hydration.AdaptiveTiming.Activity
import com.yusuaois.stillalive.feature.hydration.AdaptiveTiming.Arm
import com.yusuaois.stillalive.feature.hydration.AdaptiveTiming.Outcome
import com.yusuaois.stillalive.feature.hydration.AdaptiveTiming.Period
import com.yusuaois.stillalive.feature.hydration.AdaptiveTiming.Screen
import com.yusuaois.stillalive.feature.hydration.AdaptiveTiming.Situation
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes

/** The Thompson-sampling policy of adaptive reminder timing. */
class AdaptiveTimingTest {
    private val sitting = Situation(Activity.SITTING, Screen.OFF)
    private val walking = Situation(Activity.WALKING, Screen.ON)

    private fun rounds(situation: Situation, arm: Arm, answered: Int, total: Int) =
        List(total) { Outcome(situation.key, arm, it < answered) }

    @Test
    fun `without data every way starts at one half`() {
        Arm.entries.forEach { assertThat(AdaptiveTiming.estimate(sitting.key, it, emptyList())).isWithin(1e-9).of(0.5) }
        assertThat(AdaptiveTiming.posterior(sitting.key, Arm.NOW, emptyList())).isEqualTo(3.0 to 3.0)
    }

    @Test
    fun `a rarely seen situation borrows from the others, a frequent one follows its own data`() {
        val history = rounds(walking, Arm.NOW, 16, 20) + rounds(sitting, Arm.NOW, 0, 2)
        val shared = (16 + 0 + 1.0) / (22 + 2.0)
        assertThat(AdaptiveTiming.posterior(sitting.key, Arm.NOW, history).first).isWithin(1e-9).of(1 + 4 * shared)
        assertThat(AdaptiveTiming.estimate(sitting.key, Arm.NOW, history)).isWithin(1e-9).of((1 + 4 * shared) / 8.0)
        assertThat(AdaptiveTiming.estimate(sitting.key, Arm.NOW, history)).isGreaterThan(0.4)
        val many = rounds(walking, Arm.NOW, 16, 20) + rounds(sitting, Arm.NOW, 0, 40)
        assertThat(AdaptiveTiming.estimate(sitting.key, Arm.NOW, many)).isLessThan(0.1)
    }

    @Test
    fun `with clear data the better way wins almost always, with none every way is tried`() {
        val history = rounds(sitting, Arm.NOW, 3, 30) + rounds(sitting, Arm.WAIT, 21, 30)
        val random = Random(1)
        val chosen = List(1_000) { AdaptiveTiming.decide(sitting, history, Arm.entries, random).arm }
        assertThat(chosen.count { it == Arm.WAIT }).isGreaterThan(950)
        assertThat(AdaptiveTiming.decide(sitting, history, listOf(Arm.NOW), random).arm).isEqualTo(Arm.NOW)

        val fresh = List(3_000) { AdaptiveTiming.decide(sitting, emptyList(), Arm.entries, random).arm }.groupingBy { it }.eachCount()
        Arm.entries.forEach { assertThat(fresh.getValue(it)).isIn(1_350..1_650) }
    }

    @Test
    fun `the same seed gives the same decision and samples`() {
        val history = rounds(sitting, Arm.NOW, 4, 9) + rounds(sitting, Arm.WAIT, 5, 8)
        val a = List(20) { AdaptiveTiming.decide(sitting, history, Arm.entries, Random(42 + it)) }
        val b = List(20) { AdaptiveTiming.decide(sitting, history, Arm.entries, Random(42 + it)) }
        assertThat(a).isEqualTo(b)
        assertThat(a.first().samples.keys).containsExactlyElementsIn(Arm.entries)
    }

    @Test
    fun `the samples follow the beta distribution`() {
        val random = Random(7)
        val history = rounds(walking, Arm.NOW, 30, 30)
        val draws = List(20_000) { AdaptiveTiming.decide(sitting, history, listOf(Arm.WAIT), random).samples.getValue(Arm.WAIT) }
        assertThat(draws.average()).isWithin(0.01).of(0.5)
        val variance = draws.map { (it - 0.5) * (it - 0.5) }.average()
        assertThat(variance).isWithin(0.003).of(1.0 / 28)
        val own = List(20_000) { AdaptiveTiming.decide(walking, history, listOf(Arm.NOW), random).samples.getValue(Arm.NOW) }
        assertThat(own.average()).isWithin(0.01).of(34.875 / 36)
    }

    @Test
    fun `situations, labels, the period of the day and the waiting status`() {
        assertThat(ReminderReason.waitingFor(10.minutes)).isEqualTo(ReminderReason.WAIT_MOMENT_10)
        assertThat(ReminderReason.waitingFor(15.minutes)).isEqualTo(ReminderReason.WAIT_MOMENT_15)
        assertThat(ReminderReason.waitingFor(20.minutes)).isEqualTo(ReminderReason.WAIT_MOMENT_20)
        val zone = ZoneId.of("Europe/Berlin")
        fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 11, 24, h, m, 0, 0, zone).toInstant().toEpochMilli()
        assertThat(AdaptiveTiming.period(at(10, 59), zone)).isEqualTo(Period.MORNING)
        assertThat(AdaptiveTiming.period(at(11, 0), zone)).isEqualTo(Period.MIDDAY)
        assertThat(AdaptiveTiming.period(at(14, 0), zone)).isEqualTo(Period.AFTERNOON)
        assertThat(AdaptiveTiming.period(at(18, 0), zone)).isEqualTo(Period.EVENING)
        assertThat(AdaptiveTiming.SITUATIONS.map { it.key })
            .containsExactly("SITTING_OFF", "SITTING_ON", "STANDING_OFF", "STANDING_ON", "WALKING_OFF", "WALKING_ON").inOrder()
        assertThat(sitting.label.resolve("en")).isEqualTo("Sitting · screen off")
        assertThat(sitting.label.resolve("de")).isEqualTo("Sitzend · Bildschirm aus")
    }
}
