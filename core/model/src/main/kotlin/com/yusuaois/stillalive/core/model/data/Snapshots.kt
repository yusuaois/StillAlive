package com.yusuaois.stillalive.core.model.data

import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.id.StateId
import kotlinx.serialization.Serializable

/** Current posture as seen by plugins and UI (`DataReader.posture()`); [since] is the start of the posture segment. */
@Serializable
data class PostureSnapshot(
    val posture: Posture,
    val activityClass: ActivityClass,
    val confidence: Float,
    val since: Long,
    val updatedAt: Long,
    val sensing: Boolean,
) {
    companion object {
        fun unknown(at: Long) = PostureSnapshot(Posture.UNKNOWN, ActivityClass.UNKNOWN, 0f, at, at, sensing = false)
    }
}

/** Current value of any state; `value == null` means no open segment. */
@Serializable
data class StateSnapshot(val state: StateId, val value: String?, val since: Long?, val confidence: Float? = null)

/** Raw classifier output for one window (stream `core.activity.probabilities`). */
@Serializable
data class ClassProbabilities(val at: Long, val modelId: String, val classes: List<ActivityClass>, val probabilities: List<Double>)
