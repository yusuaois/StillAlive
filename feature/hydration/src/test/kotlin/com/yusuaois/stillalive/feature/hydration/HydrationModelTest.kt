package com.yusuaois.stillalive.feature.hydration

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.minutes

class HydrationModelTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(time: String) = LocalDateTime.parse("2026-11-21T$time:00").atZone(zone).toInstant().toEpochMilli()
    private val smart = HydrationConfig()
    private val standard = smart.copy(mode = ReminderMode.STANDARD)

    private fun state(
        now: String, intake: Double = 0.0, stepsToday: Double = 0.0, recentSteps: Double = 0.0, lastReference: String? = null, open: Boolean = true,
    ) = HydrationState(
        now = at(now), awakeStart = if (open) at("07:00") else null, awakeEnd = if (open) at("23:00") else null,
        intakeTodayMl = intake, stepsToday = stepsToday, recentSteps = recentSteps, lastReference = lastReference?.let(::at),
    )

    @Test
    fun `the goal is the user's goal, activity only adds a suggested extra`() {
        val plan = HydrationModel.plan(state("09:00", intake = 200.0, stepsToday = 3_000.0), smart)
        assertThat(plan.goalMl).isEqualTo(2_000.0)
        assertThat(plan.activityExtraMl).isWithin(1e-9).of(180.0)
        assertThat(plan.expectedMl).isWithin(1e-9).of(430.0)
        assertThat(plan.deficitMl).isWithin(1e-9).of(230.0)
        assertThat(plan.progress).isWithin(1e-9).of(0.1)
    }

    @Test
    fun `completion rate = drunk divided by the goal`() {
        assertThat(HydrationKpis.completion(1_500.0, 2_000.0)).isEqualTo(0.75)
        assertThat(HydrationKpis.completion(2_500.0, 2_000.0)).isEqualTo(1.25)
        assertThat(HydrationKpis.completion(0.0, 2_000.0)).isEqualTo(0.0)
        assertThat(HydrationKpis.completion(100.0, null)).isNull()
        assertThat(HydrationKpis.completion(100.0, 0.0)).isNull()
    }

    @Test
    fun `response rate - a drink within 30 min of the first reminder, boundary inclusive`() {
        val window = 30.minutes.inWholeMilliseconds
        val start = at("10:00")
        assertThat(HydrationKpis.responseRate(listOf(start), listOf(start + window), window)).isEqualTo(1.0)
        assertThat(HydrationKpis.responseRate(listOf(start), listOf(start + window + 1), window)).isEqualTo(0.0)
        assertThat(HydrationKpis.responseRate(listOf(start), listOf(start - 1), window)).isEqualTo(0.0)
        assertThat(HydrationKpis.responseRate(listOf(at("10:00"), at("12:00")), listOf(at("10:20"), at("10:25")), window)).isEqualTo(0.5)
        assertThat(HydrationKpis.responseRate(emptyList(), listOf(start), window)).isNull()
    }

    @Test
    fun `response rate - a round past midnight belongs to the day of its first reminder`() {
        val window = 30.minutes.inWholeMilliseconds
        val lateStart = LocalDateTime.parse("2026-11-21T23:50:00").atZone(zone).toInstant().toEpochMilli()
        val drink = LocalDateTime.parse("2026-11-22T00:10:00").atZone(zone).toInstant().toEpochMilli()
        assertThat(HydrationKpis.responseRate(listOf(lateStart), listOf(drink), window)).isEqualTo(1.0)
    }

    @Test
    fun `standard - a fixed interval after the last drink or round`() {
        assertThat(HydrationModel.plan(state("07:00"), standard).nextReminderAt).isEqualTo(at("08:00"))
        val plan = HydrationModel.plan(state("09:10", lastReference = "09:05"), standard)
        assertThat(plan.nextReminderAt).isEqualTo(at("10:05"))
        assertThat(plan.reason).isEqualTo(ReminderReason.STANDARD_INTERVAL)
        assertThat(HydrationModel.plan(state("11:00", lastReference = "09:05", recentSteps = 3_000.0), standard).nextReminderAt).isEqualTo(at("11:00"))
        assertThat(HydrationModel.plan(state("11:00", intake = 0.0), standard).largeDeficit).isFalse()
        val late = HydrationModel.plan(state("22:30", lastReference = "22:10"), standard)
        assertThat(late.nextReminderAt).isNull()
        assertThat(late.reason).isEqualTo(ReminderReason.OUTSIDE_AWAKE)
    }

    @Test
    fun `smart - when about a glass is missing, from wake-up`() {
        val plan = HydrationModel.plan(state("06:00"), smart)
        assertThat(plan.expectedMl).isEqualTo(0.0)
        assertThat(plan.nextReminderAt).isEqualTo(at("09:00"))
        assertThat(plan.reason).isEqualTo(ReminderReason.SMART_DEFICIT)
    }

    @Test
    fun `smart - the steps of the last 30 min bring the reminder forward and say so`() {
        val plan = HydrationModel.plan(state("08:00", stepsToday = 1_800.0, recentSteps = 1_800.0), smart)
        val rate = 2_000.0 / 960 + 60.0 * 1_800 / 30 / 1_000
        assertThat(plan.nextReminderAt).isEqualTo(at("08:00") + ((250 - 233.0) / rate * 60_000).roundToLong())
        assertThat(plan.reason).isEqualTo(ReminderReason.SMART_ACTIVE)
        val morning = HydrationModel.plan(state("08:00", stepsToday = 1_800.0, recentSteps = 0.0), smart)
        assertThat(morning.reason).isEqualTo(ReminderReason.SMART_DEFICIT)
        assertThat(morning.nextReminderAt!!).isGreaterThan(plan.nextReminderAt!!)
    }

    @Test
    fun `smart - ahead of plan the maximum gap applies, far behind it catches up`() {
        val ahead = HydrationModel.plan(state("09:00", intake = 1_000.0, lastReference = "08:50"), smart)
        assertThat(ahead.nextReminderAt).isEqualTo(at("10:50"))
        assertThat(ahead.reason).isEqualTo(ReminderReason.SMART_MAX_GAP)
        val behind = HydrationModel.plan(state("11:30", lastReference = "11:00"), smart)
        assertThat(behind.largeDeficit).isTrue()
        assertThat(behind.reason).isEqualTo(ReminderReason.SMART_CATCH_UP)
        assertThat(behind.nextReminderAt).isEqualTo(at("11:30"))
        assertThat(HydrationModel.plan(state("09:00", intake = 0.0, lastReference = "08:50"), smart).nextReminderAt).isEqualTo(at("09:20"))
    }

    @Test
    fun `no reminder once the awake window is over`() {
        val plan = HydrationModel.plan(state("23:30", open = false), smart)
        assertThat(plan.nextReminderAt).isNull()
        assertThat(plan.reason).isEqualTo(ReminderReason.OUTSIDE_AWAKE)
    }

    @Test
    fun `follow-up visibility ends with the response window`() {
        assertThat(smart.followUpVisible).isEqualTo(15.minutes)
        assertThat(smart.copy(followUp = 40.minutes).followUpVisible).isEqualTo(5.minutes)
    }
}
