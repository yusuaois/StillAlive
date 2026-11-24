package com.yusuaois.stillalive.core.ml.smoothing

import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture

/**
 * Smoother parameters, mirroring `ml/stillalive_ml/smoothing.py`: HMM stay probability per window (hop 1.28 s),
 * filtered probability and consecutive windows needed to switch, and the probability below which posture is UNKNOWN.
 */
data class SmootherConfig(
    val stay: Double = 0.9,
    val enter: Double = 0.6,
    val hold: Int = 2,
    val unknownBelow: Double = 0.5,
)

/** One smoothed window: class, posture, filtered probability of the class ([confidence]) and the full belief. */
data class SmoothedWindow(
    val activityClass: ActivityClass,
    val posture: Posture,
    val confidence: Double,
    val filtered: DoubleArray,
)

/** Maps the smoothed activity class to the app-level posture. */
object PostureMapper {
    fun map(activityClass: ActivityClass): Posture = when (activityClass) {
        ActivityClass.SITTING, ActivityClass.LYING -> Posture.SEDENTARY
        ActivityClass.STANDING -> Posture.STANDING
        ActivityClass.WALKING, ActivityClass.WALKING_UPSTAIRS, ActivityClass.WALKING_DOWNSTAIRS -> Posture.ACTIVE
        ActivityClass.PRESUMED_SITTING -> Posture.SEDENTARY
        ActivityClass.PHONE_STATIONARY -> Posture.NOT_CARRIED
        ActivityClass.OFF_BODY, ActivityClass.UNKNOWN -> Posture.UNKNOWN
    }
}

/**
 * Causal HMM forward filter with a sticky transition matrix and posteriors divided by class priors as emissions.
 * Switching needs [SmootherConfig.hold] windows >= [SmootherConfig.enter]; a weak best class gives UNKNOWN posture
 * but keeps the class state. Stateful: one instance per sensing session.
 */
class PostureSmoother(
    private val classes: List<ActivityClass>,
    private val priors: DoubleArray,
    private val config: SmootherConfig = SmootherConfig(),
) {
    private val k = classes.size
    private val switch = (1 - config.stay) / (k - 1)
    private var belief = DoubleArray(k) { 1.0 / k }
    private var state = -1
    private var pending = -1
    private var pendingCount = 0

    init {
        require(priors.size == k && k >= 2)
    }

    /** Forgets everything (e.g. after a gap in the sensor data). */
    fun reset() {
        belief = DoubleArray(k) { 1.0 / k }
        state = -1
        pending = -1
        pendingCount = 0
    }

    fun update(probabilities: DoubleArray): SmoothedWindow {
        require(probabilities.size == k)
        val total = belief.sum()
        val next = DoubleArray(k) { i ->
            val predicted = config.stay * belief[i] + switch * (total - belief[i])
            (probabilities[i] / priors[i]) * predicted
        }
        val norm = next.sum()
        for (i in 0 until k) next[i] /= norm
        belief = next

        var best = 0
        for (i in 1 until k) if (belief[i] > belief[best]) best = i
        when {
            state < 0 -> state = best
            best != state && belief[best] >= config.enter -> {
                pendingCount = if (pending == best) pendingCount + 1 else 1
                pending = best
                if (pendingCount >= config.hold) {
                    state = best
                    pending = -1
                    pendingCount = 0
                }
            }
            else -> {
                pending = -1
                pendingCount = 0
            }
        }
        val activityClass = classes[state]
        val posture = if (belief[best] < config.unknownBelow) Posture.UNKNOWN else PostureMapper.map(activityClass)
        return SmoothedWindow(activityClass, posture, belief[state], belief.copyOf())
    }
}
