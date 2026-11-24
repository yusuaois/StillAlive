package com.yusuaois.stillalive.core.model.activity

import kotlinx.serialization.Serializable

/**
 * Smoothed activity class, state `core.activity.class`. [OFF_BODY] and [PRESUMED_SITTING] describe a phone that was
 * put down; [PHONE_STATIONARY] is reserved and never emitted.
 */
@Serializable
enum class ActivityClass {
    WALKING,
    WALKING_UPSTAIRS,
    WALKING_DOWNSTAIRS,
    SITTING,
    STANDING,
    LYING,
    UNKNOWN,

    PHONE_STATIONARY,

    OFF_BODY,

    PRESUMED_SITTING,
    ;

    companion object {
        /** The six classes of model v1, in model output order. */
        val MODEL_V1: List<ActivityClass> = listOf(WALKING, WALKING_UPSTAIRS, WALKING_DOWNSTAIRS, SITTING, STANDING, LYING)
    }
}

/** App-level posture, state `core.activity.posture`; [NOT_CARRIED] is reserved and never emitted. */
@Serializable
enum class Posture {
    /** Sitting, reclining or lying. */
    SEDENTARY,
    STANDING,
    ACTIVE,
    UNKNOWN,

    NOT_CARRIED,
}
