package com.yusuaois.stillalive.core.sensing.pipeline

import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture

/** A change of the smoothed class or posture, with the event time of the new segment's start. */
sealed interface TrackerChange {
    val at: Long

    data class PostureChanged(
        override val at: Long,
        val from: Posture?,
        val to: Posture,
        val confidence: Double,
        val previousDurationMs: Long,
    ) : TrackerChange

    data class ClassChanged(override val at: Long, val from: ActivityClass?, val to: ActivityClass, val confidence: Double) : TrackerChange
}

/**
 * Turns per-window smoothing results into segment changes of `core.activity.class` and `core.activity.posture`.
 * A change is dated to the start of the window that detected it, a good estimate of the event time with hold 2.
 */
class PostureTracker {
    private var posture: Posture? = null
    private var postureSince = 0L
    private var activityClass: ActivityClass? = null

    val currentPosture: Posture? get() = posture
    val currentPostureSince: Long get() = postureSince

    fun update(result: WindowResult): List<TrackerChange> {
        val changes = mutableListOf<TrackerChange>()
        val at = maxOf(result.at, postureSince)
        if (result.activityClass != activityClass) {
            changes += TrackerChange.ClassChanged(at, activityClass, result.activityClass, result.confidence)
            activityClass = result.activityClass
        }
        if (result.posture != posture) {
            val previous = if (posture == null) 0L else at - postureSince
            changes += TrackerChange.PostureChanged(at, posture, result.posture, result.confidence, previous)
            posture = result.posture
            postureSince = at
        }
        return changes
    }

    fun reset() {
        posture = null
        activityClass = null
        postureSince = 0L
    }
}
