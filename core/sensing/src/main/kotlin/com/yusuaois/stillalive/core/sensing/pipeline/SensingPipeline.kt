package com.yusuaois.stillalive.core.sensing.pipeline

import com.yusuaois.stillalive.core.ml.classifier.ActivityClassifier
import com.yusuaois.stillalive.core.ml.classifier.ModelVariant
import com.yusuaois.stillalive.core.ml.features.FeatureExtractor
import com.yusuaois.stillalive.core.ml.features.FeatureExtractorV2
import com.yusuaois.stillalive.core.ml.features.FeatureSpec
import com.yusuaois.stillalive.core.ml.features.FeatureSpecV2
import com.yusuaois.stillalive.core.ml.smoothing.PostureSmoother
import com.yusuaois.stillalive.core.ml.smoothing.SmootherConfig
import com.yusuaois.stillalive.core.ml.v2.MotionModelFile
import com.yusuaois.stillalive.core.ml.v2.Placement
import com.yusuaois.stillalive.core.ml.v2.PocketRecognizer
import com.yusuaois.stillalive.core.ml.v2.RecognizerContext
import com.yusuaois.stillalive.core.ml.window.Windower
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.data.ClassProbabilities
import com.yusuaois.stillalive.core.model.data.MotionFrames
import com.yusuaois.stillalive.core.sensing.source.SensorChannel

/**
 * Everything the pipeline knows about one window: features, probabilities, smoothed class and posture, [placement]
 * (v2 only) and [at], the event time (window start, or the put-down for a phone off the body).
 */
class WindowResult(
    val start: Long,
    val end: Long,
    val variant: ModelVariant,
    val featureNames: List<String>,
    val features: DoubleArray,
    val probabilities: ClassProbabilities,
    val activityClass: ActivityClass,
    val posture: Posture,
    val confidence: Double,
    val placement: Placement? = null,
    val at: Long = start,
)

/**
 * Frames → windows → features → model → posture, synchronous and single-threaded on the runtime's pipeline
 * dispatcher. [ClassifierPipeline] (model v1) serves replays of UCI waist data, [PocketPipeline] (v2) live sensing.
 */
interface SensingPipeline {
    val modelId: String

    fun accept(frames: MotionFrames): List<WindowResult>

    /** A device state the recognizer may use (proximity `NEAR`/`FAR`, screen, media); ignored by default. */
    fun onContext(channel: SensorChannel, at: Long, value: String) = Unit

    /** Resets all state after a discontinuity of the sensor stream (sensing restarted, long gap). */
    fun reset()
}

/**
 * Model v1: spec-v1 features → logistic regression → HMM smoother. Windows with a gyroscope use the `full` model,
 * others the `acc_only` model.
 */
class ClassifierPipeline(
    private val full: ActivityClassifier?,
    private val accOnly: ActivityClassifier,
    smootherConfig: SmootherConfig = SmootherConfig(),
) : SensingPipeline {
    private val windower = Windower()
    private val extractor = FeatureExtractor()
    private val smoother = PostureSmoother(accOnly.info.classes, accOnly.info.classPriors, smootherConfig)

    override val modelId: String get() = accOnly.info.id

    init {
        require(full == null || full.info.classes == accOnly.info.classes) { "Model variants must share their classes" }
    }

    override fun accept(frames: MotionFrames): List<WindowResult> = windower.push(frames).map { window ->
        val classifier = if (window.gyro != null && full != null) full else accOnly
        val features = extractor.extract(window.acc, if (classifier === full) window.gyro else null)
        val probabilities = classifier.classify(features)
        val s = smoother.update(probabilities)
        WindowResult(
            start = window.start,
            end = window.end,
            variant = classifier.info.variant,
            featureNames = if (classifier.info.variant == ModelVariant.FULL) FeatureSpec.FULL else FeatureSpec.ACC_FEATURES,
            features = features,
            probabilities = ClassProbabilities(window.end, classifier.info.id, classifier.info.classes, probabilities.toList()),
            activityClass = s.activityClass,
            posture = s.posture,
            confidence = s.confidence,
        )
    }

    override fun reset() {
        windower.reset()
        smoother.reset()
    }
}

/**
 * Settings the v2 pipeline reads at every window: the calibrated sitting threshold (null = model default) and how
 * long a phone off the body may count as presumed sitting without an interaction.
 */
interface RecognitionSettings {
    val sitThreshold: Double?

    val presumedCapMs: Long

    object Defaults : RecognitionSettings {
        override val sitThreshold: Double? = null
        override val presumedCapMs: Long = PocketRecognizer.DEFAULT_PRESUMED_CAP_MS
    }
}

/**
 * Activity recognition v2: spec-v2 features → [PocketRecognizer]. Proximity, screen and media arrive through
 * [onContext]; per window the recognizer sees the state at the window's end and what happened since the last one.
 */
class PocketPipeline(
    private val model: MotionModelFile,
    private val settings: RecognitionSettings = RecognitionSettings.Defaults,
) : SensingPipeline {
    private val windower = Windower()
    private val extractor = FeatureExtractorV2()
    private val recognizer = PocketRecognizer(model)

    private var proximityNear: Boolean? = null
    private var nearSinceLastWindow = false
    private var screen: String? = null
    private var mediaPlaying: Boolean? = null
    private var unlockedSinceLastWindow = false
    private var mediaStartedSinceLastWindow = false

    override val modelId: String get() = model.modelId

    override fun onContext(channel: SensorChannel, at: Long, value: String) {
        when (channel) {
            SensorChannel.PROXIMITY -> {
                proximityNear = value == NEAR
                if (value == NEAR) nearSinceLastWindow = true
            }
            SensorChannel.SCREEN -> {
                if (value == "UNLOCKED" && screen != "UNLOCKED") unlockedSinceLastWindow = true
                screen = value
            }
            SensorChannel.MEDIA -> {
                val playing = value == "PLAYING"
                if (playing && mediaPlaying != true) mediaStartedSinceLastWindow = true
                mediaPlaying = playing
            }
            else -> Unit
        }
    }

    override fun accept(frames: MotionFrames): List<WindowResult> = windower.push(frames).map { window ->
        val withGyro = window.gyro != null
        val features = extractor.extract(window.acc, window.gyro)
        val near = when {
            nearSinceLastWindow || proximityNear == true -> true
            proximityNear == false -> false
            else -> null
        }
        val ctx = RecognizerContext(near, screen, mediaPlaying, unlockedSinceLastWindow, mediaStartedSinceLastWindow)
        nearSinceLastWindow = false
        unlockedSinceLastWindow = false
        mediaStartedSinceLastWindow = false
        recognizer.sitThreshold = settings.sitThreshold ?: model.recognizer.sitThreshold
        recognizer.presumedCapMs = settings.presumedCapMs
        val d = recognizer.update(window.start, features, withGyro, ctx)
        WindowResult(
            start = window.start,
            end = window.end,
            variant = if (withGyro) ModelVariant.FULL else ModelVariant.ACC_ONLY,
            featureNames = FeatureSpecV2.names(withGyro),
            features = features,
            probabilities = ClassProbabilities(window.end, model.modelId, PocketRecognizer.CLASSES, recognizer.lastProbabilities.toList()),
            activityClass = d.activityClass,
            posture = d.posture,
            confidence = d.confidence,
            placement = d.placement,
            at = d.offBodySince ?: window.start,
        )
    }

    override fun reset() {
        windower.reset()
        recognizer.reset()
    }

    companion object {
        const val NEAR = "NEAR"
        const val FAR = "FAR"
    }
}
