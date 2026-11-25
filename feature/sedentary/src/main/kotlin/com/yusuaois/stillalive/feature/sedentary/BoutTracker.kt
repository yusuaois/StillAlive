package com.yusuaois.stillalive.feature.sedentary

import com.yusuaois.stillalive.core.model.activity.Posture

/** What the bout state machine decides; all times are event times (epoch ms). */
sealed interface BoutEvent {
    /** SEDENTARY lasted [SedentaryConfig.minBoutStart]: a bout that began at [start]. */
    data class Started(val start: Long) : BoutEvent

    /**
     * The bout ended at [end]: with a break ([isBreak], STANDING/ACTIVE for [SedentaryConfig.minBreak], dated to the
     * break's start) or because the posture stayed unknown longer than the tolerance (dated to when it became unknown).
     */
    data class Ended(val start: Long, val end: Long, val isBreak: Boolean) : BoutEvent
}

/**
 * Pure sedentary bout state machine: SEDENTARY for `minBoutStart` starts a bout, STANDING/ACTIVE for `minBreak` ends
 * it with a break, UNKNOWN longer than `unknownTolerance` ends it without one. Feed posture changes with their event
 * time, let time pass with [advance]; [nextDeadline] says when the next decision may fall.
 */
class BoutTracker(var config: SedentaryConfig) {
    private var sedentarySince: Long? = null
    private var boutStart: Long? = null
    private var breakSince: Long? = null
    private var unknownSince: Long? = null

    val currentBoutStart: Long? get() = boutStart

    /** The posture is [posture] (null = no data) from event time [at] on. Returns the decisions that fell until [at]. */
    fun onPosture(posture: Posture?, at: Long): List<BoutEvent> {
        val events = advance(at)
        val known = posture?.takeIf { it != Posture.UNKNOWN && it != Posture.NOT_CARRIED }
        if (boutStart == null) {
            sedentarySince = if (known == Posture.SEDENTARY) sedentarySince ?: at else null
        } else {
            when (known) {
                Posture.SEDENTARY -> {
                    breakSince = null
                    unknownSince = null
                }
                Posture.STANDING, Posture.ACTIVE -> {
                    unknownSince = null
                    if (breakSince == null) breakSince = at
                }
                else -> if (unknownSince == null) unknownSince = at
            }
        }
        return events + advance(at)
    }

    /** Applies every decision whose deadline is at or before [now]. */
    fun advance(now: Long): List<BoutEvent> {
        val events = mutableListOf<BoutEvent>()
        while (true) {
            val deadline = nextDeadline() ?: break
            if (deadline > now) break
            events += decide(deadline)
        }
        return events
    }

    fun nextDeadline(): Long? {
        if (boutStart == null) return sedentarySince?.let { it + config.minBoutStart.inWholeMilliseconds }
        val breakAt = breakSince?.let { it + config.minBreak.inWholeMilliseconds }
        val unknownAt = unknownSince?.let { it + config.unknownTolerance.inWholeMilliseconds }
        return listOfNotNull(breakAt, unknownAt).minOrNull()
    }

    /** Drops all state (session end, posture history no longer trustworthy). */
    fun reset() {
        sedentarySince = null
        boutStart = null
        breakSince = null
        unknownSince = null
    }

    private fun decide(deadline: Long): BoutEvent {
        val start = boutStart
        if (start == null) {
            val since = checkNotNull(sedentarySince)
            boutStart = since
            sedentarySince = null
            return BoutEvent.Started(since)
        }
        val breakAt = breakSince?.let { it + config.minBreak.inWholeMilliseconds }
        val event = if (breakAt != null && breakAt == deadline) {
            BoutEvent.Ended(start, checkNotNull(breakSince), isBreak = true)
        } else {
            BoutEvent.Ended(start, checkNotNull(unknownSince), isBreak = false)
        }
        boutStart = null
        breakSince = null
        unknownSince = null
        sedentarySince = null
        return event
    }
}
