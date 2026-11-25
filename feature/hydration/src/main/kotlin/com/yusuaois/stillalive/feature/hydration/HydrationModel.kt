package com.yusuaois.stillalive.feature.hydration

import kotlin.math.roundToLong

/**
 * Inputs of the hydration plan (times epoch ms): today's awake window `[awakeStart, awakeEnd)` (null once over), the
 * steps of the last 30 min as [recentSteps], and the later of the last intake and last round start as [lastReference].
 */
data class HydrationState(
    val now: Long,
    val awakeStart: Long?,
    val awakeEnd: Long?,
    val intakeTodayMl: Double,
    val stepsToday: Double = 0.0,
    val recentSteps: Double = 0.0,
    val lastReference: Long? = null,
)

/** Result of [HydrationModel.plan]; [nextReminderAt] is null outside the awake window. */
data class HydrationPlan(
    val goalMl: Double,
    val expectedMl: Double,
    val deficitMl: Double,
    val progress: Double,
    val activityExtraMl: Double,
    val nextReminderAt: Long?,
    val reason: ReminderReason,
    val largeDeficit: Boolean,
)

/**
 * Plans the next drink reminder. Standard: a fixed interval after the reference. Smart: expected intake
 * `E(t) = G · f_awake(t) + b · steps / 1000`, due when the deficit `E − I` reaches one glass at the current rate,
 * clamped to `[ref + minGap, ref + maxGap]` inside the awake window. Not medical advice.
 */
object HydrationModel {
    private const val MINUTE = 60_000.0

    fun plan(s: HydrationState, c: HydrationConfig): HydrationPlan {
        val goal = c.goalMl.toDouble()
        val extra = c.stepBonusMlPer1000 * s.stepsToday / 1_000
        val start = s.awakeStart
        val end = s.awakeEnd
        val fraction = when {
            start == null || end == null -> 1.0
            s.now <= start -> 0.0
            else -> ((s.now - start).toDouble() / (end - start)).coerceIn(0.0, 1.0)
        }
        val expected = goal * fraction + extra
        val deficit = expected - s.intakeTodayMl
        val progress = if (goal > 0) s.intakeTodayMl / goal else 0.0
        val large = c.mode == ReminderMode.SMART && deficit >= c.largeDeficitFactor * c.glassMl
        fun result(next: Long?, reason: ReminderReason) = HydrationPlan(goal, expected, deficit, progress, extra, next, reason, large)

        if (start == null || end == null) return result(null, ReminderReason.OUTSIDE_AWAKE)
        val ref = maxOf(s.lastReference ?: start, start)

        if (c.mode == ReminderMode.STANDARD) {
            val at = maxOf(ref + c.standardInterval.inWholeMilliseconds, s.now)
            return if (at < end) result(at, ReminderReason.STANDARD_INTERVAL) else result(null, ReminderReason.OUTSIDE_AWAKE)
        }

        val awakeMinutes = (end - start) / MINUTE
        val baseRate = goal / awakeMinutes
        val activityRate = c.stepBonusMlPer1000 * s.recentSteps / HydrationDefaults.ACTIVITY_WINDOW.inWholeMinutes / 1_000
        val from = maxOf(s.now, start)
        val low = ref + c.minGap.inWholeMilliseconds
        val high = ref + c.effectiveMaxGap.inWholeMilliseconds
        fun raw(d: Double, rate: Double): Long {
            val missing = c.glassMl - d
            return from + if (missing <= 0) 0L else (missing / rate * MINUTE).roundToLong()
        }
        fun clamp(t: Long) = maxOf(t.coerceIn(low, high), s.now)
        val withActivity = raw(deficit, baseRate + activityRate)
        val at = clamp(withActivity)
        val recentExtra = c.stepBonusMlPer1000 * s.recentSteps / 1_000
        val withoutActivity = clamp(raw(deficit - recentExtra, baseRate))
        val reason = when {
            large -> ReminderReason.SMART_CATCH_UP
            withActivity > high -> ReminderReason.SMART_MAX_GAP
            withoutActivity - at >= HydrationDefaults.ACTIVE_EARLIER.inWholeMilliseconds -> ReminderReason.SMART_ACTIVE
            else -> ReminderReason.SMART_DEFICIT
        }
        return if (at < end) result(at, reason) else result(null, ReminderReason.OUTSIDE_AWAKE)
    }
}

/** Pure KPI formulas of the hydration plugin. */
object HydrationKpis {
    /** Goal completion: intake ÷ goal; null without a goal. */
    fun completion(intakeMl: Double, goalMl: Double?): Double? = goalMl?.takeIf { it > 0 }?.let { intakeMl / it }

    /**
     * Response rate: the share of [roundStarts] (first reminders shown) with an intake within [windowMs] after the
     * start, inclusive; null if no round started.
     */
    fun responseRate(roundStarts: List<Long>, intakeTimes: List<Long>, windowMs: Long): Double? {
        if (roundStarts.isEmpty()) return null
        val sorted = intakeTimes.sorted()
        val answered = roundStarts.count { start ->
            val i = sorted.binarySearch(start).let { if (it < 0) -it - 1 else it }
            i < sorted.size && sorted[i] <= start + windowMs
        }
        return answered.toDouble() / roundStarts.size
    }
}
