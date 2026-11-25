package com.yusuaois.stillalive.demo

import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.runtime.ReplayRequest
import com.yusuaois.stillalive.core.runtime.ReplaySource
import com.yusuaois.stillalive.core.runtime.history.DayPerturbation
import com.yusuaois.stillalive.core.runtime.history.DayTemplate
import com.yusuaois.stillalive.core.runtime.history.DemoHistoryConfig
import com.yusuaois.stillalive.core.runtime.history.ReactionModel
import com.yusuaois.stillalive.core.runtime.history.ScheduledAction
import com.yusuaois.stillalive.core.runtime.history.ShownReminder
import com.yusuaois.stillalive.core.runtime.history.SimulatedReaction
import com.yusuaois.stillalive.core.runtime.timeline.PostureTimeline
import com.yusuaois.stillalive.core.runtime.timeline.PostureTimelineBuilder
import com.yusuaois.stillalive.core.runtime.timeline.TimelineSpan
import com.yusuaois.stillalive.core.runtime.timeline.postureTimeline
import com.yusuaois.stillalive.core.sensing.replay.ReplaySpeed
import com.yusuaois.stillalive.feature.hydration.HydrationIds
import com.yusuaois.stillalive.feature.hydration.HydrationManifest
import com.yusuaois.stillalive.feature.sedentary.SedentaryIds
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.roundToLong
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The simulated person behind the demo history: the *Office day* scenario on weekdays, with a morning before and an
 * evening after it, and a lighter day at weekends.
 */
object DemoHistory {
    /** Fixed seed, so every run produces the same history. */
    const val SEED = 20_261_121L

    fun config(days: Int) = DemoHistoryConfig(days, SEED, OfficeDayTemplate, DailyVariation, DemoReactions)

    /** A scenario replay on [date] (null = today) with [days] of demo history before it (0 = none). */
    fun replayRequest(scenarioId: String, speed: ReplaySpeed, days: Int, date: LocalDate? = null) =
        ReplayRequest(ReplaySource.ScenarioReplay(scenarioId, date, speed), demoHistory = if (days > 0) config(days) else null)
}

object OfficeDayTemplate : DayTemplate {
    override val id = "office_day"

    override fun plan(date: LocalDate, zone: ZoneId): PostureTimeline {
        val weekend = date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY
        val start = date.atTime(if (weekend) LocalTime.of(8, 15) else LocalTime.of(7, 0)).atZone(zone).toInstant().toEpochMilli()
        val activity = ACTIVITY[Random(DemoHistory.SEED xor date.toEpochDay()).nextInt(ACTIVITY.size)]
        return postureTimeline(start) { if (weekend) weekendDay(activity) else officeDay(activity) }
    }

    /** Share of the planned walking that is walked on a quiet, a normal and an active day (the rest is standing). */
    private val ACTIVITY = listOf(0.5, 0.75, 1.0)

    /**
     * [total] minutes on one's feet — errands, chores, a stroll — walking the share [walked] of every 10 minutes and
     * standing the rest, so the sitting time does not change and the person keeps moving.
     */
    private fun PostureTimelineBuilder.walkOrStand(total: Int, walked: Double) {
        var left = total
        while (left > 0) {
            val chunk = minOf(10, left)
            val w = (chunk * walked).roundToLong().coerceAtLeast(1)
            walk(w.minutes)
            if (chunk - w > 0) stand((chunk - w).minutes)
            left -= chunk
        }
    }

    /**
     * 07:00 – 22:20; 08:30 – 18:30 is exactly the replay's office day (`office_day.json`). About 10,500–14,000 steps with
     * the walks after stand-up reminders — a little more active than the average colleague, never above 15,000.
     */
    private fun PostureTimelineBuilder.officeDay(activity: Double) {
        stand(10.minutes); sit(25.minutes); walk(5.minutes); stand(10.minutes); sit(40.minutes)
        walk(12.minutes); stand(3.minutes); upstairs(2.minutes); sit(63.minutes)
        walk(5.minutes); stand(5.minutes); sit(55.minutes)
        walk(2.minutes); sit(31.minutes + 30.seconds); stand(30.seconds); sit(31.minutes)
        downstairs(2.minutes); walk(6.minutes); sit(30.minutes); walk(12.minutes)
        sit(85.minutes); walk(5.minutes); sit(48.minutes); stand(5.minutes); sit(77.minutes); walk(5.minutes); sit(55.minutes)
        walk(15.minutes); upstairs(2.minutes); stand(13.minutes); lie(30.minutes)
        sit(35.minutes); stand(15.minutes); walkOrStand(30, activity * 0.5); sit(95.minutes); stand(5.minutes); sit(40.minutes); stand(10.minutes)
    }

    /** 08:15 – 22:00: errands and a walk, a nap, a film. About 5,500–9,500 steps, depending on the day. */
    private fun PostureTimelineBuilder.weekendDay(activity: Double) {
        stand(15.minutes); sit(30.minutes); walkOrStand(20, 0.35 * activity); stand(25.minutes); sit(25.minutes)
        walkOrStand(60, 0.4 * activity); sit(40.minutes); lie(45.minutes)
        walkOrStand(40, 0.35 * activity); stand(20.minutes); sit(50.minutes); walkOrStand(15, 0.4 * activity); sit(35.minutes); stand(15.minutes)
        walkOrStand(45, 0.35 * activity); sit(30.minutes); stand(20.minutes); walkOrStand(25, 0.3 * activity)
        sit(40.minutes); stand(20.minutes); sit(110.minutes); stand(10.minutes); sit(60.minutes); stand(10.minutes); lie(20.minutes)
    }

    /**
     * Drinks without a reminder — logged directly on Home (quick add 150 / 250 / 500 or a custom amount): at meals, a
     * coffee and a can in the afternoon, each ± 15 min; each one is forgotten with probability 0.3, so the completion
     * rate varies from day to day.
     */
    override fun actions(date: LocalDate, zone: ZoneId, random: Random): List<ScheduledAction> {
        val weekend = date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY
        val drinks = if (weekend) {
            listOf("08:45" to 250, "13:00" to 500, "16:00" to 250, "19:00" to 330)
        } else {
            listOf("07:15" to 250, "10:30" to 150, "12:45" to 500, "15:30" to 150, "19:00" to 330)
        }
        return drinks.mapNotNull { (time, ml) ->
            val at = date.atTime(LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli() + random.nextLong(-15, 16) * 60_000
            if (random.nextDouble() < 0.3) null else ScheduledAction(at, HydrationManifest.ID, HydrationIds.ACTION_INTAKE, buildJsonObject { put("ml", ml) })
        }
    }
}

/**
 * Seeded day-to-day variation: the day starts up to 20 min earlier or later, every span lasts 85–115 % of its planned
 * length (spans under two minutes stay as they are), and a long sitting block is split by a short walk with p = 0.3.
 */
object DailyVariation : DayPerturbation {
    override fun perturb(plan: PostureTimeline, random: Random): PostureTimeline {
        val shift = random.nextLong(-20, 21) * 60_000
        val spans = mutableListOf<Pair<ActivityClass, Long>>()
        for (span in plan.spans) {
            val ms = if (span.durationMs < 2 * 60_000) span.durationMs else (span.durationMs * random.nextDouble(0.85, 1.15)).roundToLong()
            if (span.activity == ActivityClass.SITTING && ms >= 40 * 60_000 && random.nextDouble() < 0.3) {
                val first = (ms * random.nextDouble(0.35, 0.65)).roundToLong()
                spans += ActivityClass.SITTING to first
                spans += ActivityClass.WALKING to random.nextLong(3, 6) * 60_000
                spans += ActivityClass.SITTING to ms - first
            } else {
                spans += span.activity to ms
            }
        }
        var cursor = plan.start + shift
        return PostureTimeline(spans.map { (activity, ms) -> TimelineSpan(cursor, cursor + ms, activity).also { cursor += ms } })
    }
}

/**
 * A simulated office worker: follows about half of the stand-up reminders, snoozes or swipes some; logs a glass for 5,
 * 40 or 70 % of the drink reminders by day, 1.5 times as often while up and 0.75 times while sitting (assumed factors,
 * not a finding from real data), and ignores the rest. Other notifications are swiped away or ignored.
 */
object DemoReactions : ReactionModel {
    private const val MIN = 60_000L
    private const val DAY_MS = 86_400_000L

    private val COMPLIANCE = listOf(0.05, 0.4, 0.7)
    private const val UP_FACTOR = 1.5
    private const val SITTING_FACTOR = 0.75
    private const val MAX_COMPLIANCE = 0.9

    override fun react(reminder: ShownReminder, random: Random): SimulatedReaction {
        val p = random.nextDouble()
        val after = { from: Long, to: Long -> random.nextLong(from * MIN, to * MIN + 1) }
        return when (reminder.category) {
            SedentaryIds.CATEGORY -> when {
                p < 0.55 -> SimulatedReaction.Comply(after(1, 6), after(3, 8))
                p < 0.70 && "snooze" in reminder.actionIds -> SimulatedReaction.Action("snooze", after(0, 2))
                p < 0.80 -> SimulatedReaction.Dismiss(after(1, 5))
                else -> SimulatedReaction.Ignore
            }
            HydrationIds.CATEGORY -> {
                val day = COMPLIANCE[Math.floorMod(reminder.shownAt / DAY_MS, COMPLIANCE.size.toLong()).toInt()]
                val log = when (reminder.posture) {
                    Posture.STANDING, Posture.ACTIVE -> minOf(day * UP_FACTOR, MAX_COMPLIANCE)
                    Posture.SEDENTARY -> day * SITTING_FACTOR
                    else -> day
                }
                if (HydrationIds.BUTTON_LATER in reminder.actionIds) {
                    when {
                        p < log -> SimulatedReaction.Action(HydrationIds.BUTTON_LOG, after(1, 12))
                        p < log + 0.12 -> SimulatedReaction.Action(HydrationIds.BUTTON_LATER, after(0, 3))
                        p < log + 0.24 -> SimulatedReaction.Action(HydrationIds.BUTTON_IGNORE, after(0, 2))
                        p < log + 0.30 -> SimulatedReaction.Dismiss(after(1, 5))
                        else -> SimulatedReaction.Ignore
                    }
                } else {
                    when {
                        p < log -> SimulatedReaction.Action(HydrationIds.BUTTON_LOG, after(1, 10))
                        p < log + 0.15 -> SimulatedReaction.Action(HydrationIds.BUTTON_IGNORE, after(0, 2))
                        else -> SimulatedReaction.Ignore
                    }
                }
            }
            else -> if (p < 0.5) SimulatedReaction.Dismiss(after(1, 10)) else SimulatedReaction.Ignore
        }
    }
}
