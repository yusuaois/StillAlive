package com.yusuaois.stillalive.core.sensing.diagnostics

import com.yusuaois.stillalive.core.model.data.StateSegment
import kotlinx.serialization.Serializable

/**
 * One long-run heartbeat, written once per domain minute and at every process start: tick, actual run time, battery
 * and both Android time bases. `elapsedMs` includes deep sleep and `uptimeMs` does not, so their difference between
 * two heartbeats of one process is the time the CPU was suspended.
 */
@Serializable
data class HeartbeatSample(
    val tick: Long,
    val at: Long,
    val elapsedMs: Long,
    val uptimeMs: Long,
    val batteryPercent: Double? = null,
    val chargeCounterUah: Long? = null,
    val plugged: Boolean = false,
    val processStart: Boolean = false,
    val wakeLock: Boolean? = null,
)

@Serializable
data class Interruption(val from: Long, val to: Long, val durationS: Double)

/**
 * Result of a long-run test; times in epoch ms, durations in s or h as named. [lateHeartbeats] ran more than 10 s
 * after their tick; [deepSleepShare] is 1 − Δuptime / Δelapsed between heartbeats of one process.
 */
@Serializable
data class LongRunSummary(
    val startedAt: Long,
    val endedAt: Long,
    val durationH: Double,
    val sensingCoverage: Double,
    val interruptions: List<Interruption>,
    val interruptionCount: Int,
    val interruptionTotalS: Double,
    val longestInterruptionS: Double,
    val screenOffShare: Double?,
    val heartbeats: Int,
    val lateHeartbeats: Int,
    val maxHeartbeatDelayS: Double?,
    val processStarts: Int,
    val deepSleepShare: Double?,
    val wakeLock: Boolean?,
    val batteryStartPercent: Double?,
    val batteryEndPercent: Double?,
    val batteryPercentPerHour: Double?,
    val chargeStartMah: Double?,
    val chargeEndMah: Double?,
    val mahPerHour: Double?,
    val pluggedDuringTest: Boolean,
)

/** Summarises a long-run test from the sensing and screen state segments and the heartbeats. */
object LongRunAnalysis {
    private const val LATE_MS = 10_000L

    fun analyze(
        startedAt: Long,
        endedAt: Long,
        sensing: List<StateSegment>,
        screen: List<StateSegment>,
        samples: List<HeartbeatSample>,
        minInterruptionMs: Long = 1_000,
    ): LongRunSummary {
        require(endedAt > startedAt) { "the test must end after it started" }
        val total = (endedAt - startedAt).toDouble()
        val running = clip(sensing.filter { it.value == "RUNNING" }, startedAt, endedAt)
        val interruptions = uncovered(running, startedAt, endedAt).filter { it.second - it.first >= minInterruptionMs }
            .map { (from, to) -> Interruption(from, to, Stats.round((to - from) / 1000.0, 1)) }
        val covered = running.sumOf { it.second - it.first }
        val screenOff = clip(screen.filter { it.value == "OFF" }, startedAt, endedAt).sumOf { it.second - it.first }

        val ordered = samples.sortedBy { it.at }
        val delays = ordered.filterNot { it.processStart }.map { it.at - it.tick }
        var suspended = 0L
        var elapsed = 0L
        for ((a, b) in ordered.zipWithNext()) {
            if (b.processStart) continue
            val dElapsed = b.elapsedMs - a.elapsedMs
            val dUptime = b.uptimeMs - a.uptimeMs
            if (dElapsed <= 0) continue
            elapsed += dElapsed
            suspended += (dElapsed - dUptime).coerceAtLeast(0)
        }
        val hours = total / 3_600_000.0
        val withBattery = ordered.filter { it.batteryPercent != null }
        val withCharge = ordered.filter { it.chargeCounterUah != null }
        val bStart = withBattery.firstOrNull()?.batteryPercent
        val bEnd = withBattery.lastOrNull()?.batteryPercent
        val cStart = withCharge.firstOrNull()?.chargeCounterUah?.let { it / 1000.0 }
        val cEnd = withCharge.lastOrNull()?.chargeCounterUah?.let { it / 1000.0 }
        val wakeLocks = ordered.mapNotNull { it.wakeLock }.distinct()
        return LongRunSummary(
            startedAt = startedAt,
            endedAt = endedAt,
            durationH = Stats.round(hours, 2),
            sensingCoverage = Stats.round(covered / total, 4),
            interruptions = interruptions,
            interruptionCount = interruptions.size,
            interruptionTotalS = Stats.round(interruptions.sumOf { it.durationS }, 1),
            longestInterruptionS = interruptions.maxOfOrNull { it.durationS } ?: 0.0,
            screenOffShare = if (screen.isEmpty()) null else Stats.round(screenOff / total, 4),
            heartbeats = ordered.size,
            lateHeartbeats = delays.count { it > LATE_MS },
            maxHeartbeatDelayS = delays.maxOrNull()?.let { Stats.round(it / 1000.0, 1) },
            processStarts = ordered.count { it.processStart },
            deepSleepShare = if (elapsed > 0) Stats.round(suspended.toDouble() / elapsed, 4) else null,
            wakeLock = wakeLocks.singleOrNull(),
            batteryStartPercent = bStart,
            batteryEndPercent = bEnd,
            batteryPercentPerHour = if (bStart != null && bEnd != null && hours > 0) Stats.round((bStart - bEnd) / hours, 2) else null,
            chargeStartMah = cStart?.let { Stats.round(it, 1) },
            chargeEndMah = cEnd?.let { Stats.round(it, 1) },
            mahPerHour = if (cStart != null && cEnd != null && hours > 0) Stats.round((cStart - cEnd) / hours, 1) else null,
            pluggedDuringTest = ordered.any { it.plugged },
        )
    }

    /** Segments clipped to [from, to), merged where they touch or overlap; open segments end at [to]. */
    private fun clip(segments: List<StateSegment>, from: Long, to: Long): List<Pair<Long, Long>> {
        val parts = segments.map { maxOf(it.start, from) to minOf(it.end ?: to, to) }.filter { it.second > it.first }.sortedBy { it.first }
        val merged = ArrayList<Pair<Long, Long>>()
        for (p in parts) {
            val last = merged.lastOrNull()
            if (last != null && p.first <= last.second) merged[merged.size - 1] = last.first to maxOf(last.second, p.second) else merged += p
        }
        return merged
    }

    private fun uncovered(covered: List<Pair<Long, Long>>, from: Long, to: Long): List<Pair<Long, Long>> {
        val gaps = ArrayList<Pair<Long, Long>>()
        var cursor = from
        for ((s, e) in covered) {
            if (s > cursor) gaps += cursor to s
            cursor = maxOf(cursor, e)
        }
        if (cursor < to) gaps += cursor to to
        return gaps
    }
}
