package com.yusuaois.stillalive.core.ml.v2

import com.yusuaois.stillalive.core.ml.features.FeatureSpec
import com.yusuaois.stillalive.core.ml.features.FeatureSpecV2
import com.yusuaois.stillalive.core.ml.smoothing.PostureSmoother
import com.yusuaois.stillalive.core.ml.smoothing.SmootherConfig
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture
import kotlin.math.exp

/** Where the phone is: in a pocket, in the hand or off the body. */
enum class Placement { POCKET, HAND, OFF_BODY }

/**
 * What the app knows at a window's end, null = unknown; mirrors `Context` in `recognizer_v2.py`. [screen] is OFF, ON
 * or UNLOCKED; [interaction] is true only for changes the person causes (an unlock, media start), not lasting states.
 */
data class RecognizerContext(
    val proximityNear: Boolean? = null,
    val screen: String? = null,
    val mediaPlaying: Boolean? = null,
    val unlockedEvent: Boolean = false,
    val mediaStartEvent: Boolean = false,
) {
    val interaction: Boolean get() = unlockedEvent || mediaStartEvent
}

/** The recognizer's verdict for one window; [offBodySince] is the put-down time, [pSit] is NaN while off the body. */
data class Decision(
    val start: Long,
    val end: Long,
    val placement: Placement,
    val activityClass: ActivityClass,
    val posture: Posture,
    val confidence: Double,
    val offBodySince: Long? = null,
    val pSit: Double = Double.NaN,
)

/**
 * Activity recognition v2, ported from `ml/stillalive_ml/recognizer_v2.py`: pocket from proximity, motion model,
 * still split into sitting or standing by thigh angle, off-body detection with presumed sitting up to [presumedCapMs].
 * Stateful and single-threaded: one instance per continuous sensing run; [reset] after a gap.
 */
class PocketRecognizer(
    model: MotionModelFile,
    private val config: RecognizerConfig = model.recognizer,
    sitThreshold: Double? = null,
    var presumedCapMs: Long = DEFAULT_PRESUMED_CAP_MS,
    smootherConfig: SmootherConfig = SmootherConfig(),
) {
    var sitThreshold: Double = sitThreshold ?: config.sitThreshold

    private val full = MotionClassifier(model, withGyro = true)
    private val accOnly = MotionClassifier(model, withGyro = false)
    private val priors = model.smootherPriors.toDoubleArray()
    private val smootherFactory = { PostureSmoother(CLASSES, priors, smootherConfig) }
    private var smoother = smootherFactory()

    private var pocket = true
    private var farCount = 0
    private var lastPocketStill: Posture? = null
    private var runPosture: Posture? = null
    private var runStart = 0L
    private var stablePosture: Posture? = null
    private var candidateStart: Long? = null
    private var candidateCount = 0
    private var offBodySince: Long? = null
    private var presumed = false
    private var capFrom = 0L

    val isOffBody: Boolean get() = offBodySince != null

    var lastProbabilities: DoubleArray = DoubleArray(CLASSES.size)
        private set

    fun reset() {
        smoother = smootherFactory()
        pocket = true
        farCount = 0
        lastPocketStill = null
        runPosture = null
        runStart = 0L
        stablePosture = null
        candidateStart = null
        candidateCount = 0
        offBodySince = null
        presumed = false
        capFrom = 0L
        lastProbabilities = DoubleArray(CLASSES.size)
    }

    fun update(start: Long, features: DoubleArray, hasGyro: Boolean, ctx: RecognizerContext): Decision {
        val end = start + FeatureSpec.WINDOW * FRAME_MS
        val names = FeatureSpecV2.names(hasGyro)
        val incl = features[names.indexOf("incl_long")]
        val align = features[names.indexOf("grav_align")]
        val gyro = if (hasGyro) features[names.indexOf("gyro_mag_mean")] else Double.NaN
        val std = features[names.indexOf("acc_mag_std")]

        when (ctx.proximityNear) {
            true -> { pocket = true; farCount = 0 }
            false -> { farCount++; if (farCount >= config.pocketLeave) pocket = false }
            null -> Unit
        }

        val atFloor = if (hasGyro) gyro < config.floorGyro else std < config.floorAcc
        val candidate = ctx.proximityNear != true && align >= config.alignMin && atFloor
        offBodySince?.let { since ->
            val pickup = align < config.pickupAlign || (if (hasGyro) gyro > config.pickupGyro else std > config.pickupAcc)
            if (pickup) {
                offBodySince = null
                candidateStart = null
                candidateCount = 0
                runPosture = null
                runStart = start
            } else {
                if (ctx.interaction) {
                    presumed = true
                    capFrom = end
                    stablePosture = Posture.SEDENTARY
                }
                if (presumed && end - capFrom > presumedCapMs) presumed = false
                return offBody(start, end, since)
            }
        }
        if (candidate) {
            if (candidateCount == 0) candidateStart = start
            candidateCount++
        } else {
            candidateCount = 0
            candidateStart = null
        }
        if (candidateCount >= config.enterWindows) {
            val since = candidateStart!!
            offBodySince = since
            presumed = stablePosture == Posture.SEDENTARY || ctx.interaction
            capFrom = if (ctx.interaction) end else since
            return offBody(start, end, since)
        }

        val pm = (if (hasGyro) full else accOnly).classify(features)
        val pSit = if (pocket) sigmoid(config.sitSlope * (sitThreshold - incl))
        else if (lastPocketStill == Posture.STANDING) 1 - config.handHold else config.handHold
        val p = doubleArrayOf(pm[0], pm[1], pm[2], pm[3] * pSit, pm[3] * (1 - pSit), 0.0)
        lastProbabilities = p
        val s = smoother.update(p)
        val posture = s.posture
        if (pocket && (posture == Posture.SEDENTARY || posture == Posture.STANDING)) lastPocketStill = posture
        if (posture != runPosture) {
            runPosture = posture
            runStart = start
        }
        if (posture != Posture.UNKNOWN && end - runStart >= config.priorMinMs) stablePosture = posture
        return Decision(start, end, if (pocket) Placement.POCKET else Placement.HAND, s.activityClass, posture, s.confidence, null, pSit)
    }

    private fun offBody(start: Long, end: Long, since: Long): Decision {
        lastProbabilities = DoubleArray(CLASSES.size)
        val activityClass = if (presumed) ActivityClass.PRESUMED_SITTING else ActivityClass.OFF_BODY
        val posture = if (presumed) Posture.SEDENTARY else Posture.UNKNOWN
        return Decision(start, end, Placement.OFF_BODY, activityClass, posture, 1.0, since)
    }

    private fun sigmoid(v: Double) = 1.0 / (1.0 + exp(-v))

    companion object {
        const val FRAME_MS = 20L
        const val DEFAULT_PRESUMED_CAP_MS = 2 * 3_600_000L

        val CLASSES: List<ActivityClass> = ActivityClass.MODEL_V1
    }
}
