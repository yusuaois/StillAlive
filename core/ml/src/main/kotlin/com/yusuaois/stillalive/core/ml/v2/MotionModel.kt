package com.yusuaois.stillalive.core.ml.v2

import com.yusuaois.stillalive.core.ml.features.FeatureSpecV2
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.exp

/**
 * Model file in format `stillalive.motion/1` (`activity_v2.json`, written by `ml/train_v2.py`): the v2 motion model
 * (walking, upstairs, downstairs, still) and the recognizer's parameters.
 */
@Serializable
data class MotionModelFile(
    val format: String,
    val modelId: String,
    val featureSpecVersion: Int,
    val motionClasses: List<String>,
    val smootherPriors: List<Double>,
    val variants: Map<String, MotionVariant>,
    val recognizer: RecognizerConfig,
) {
    companion object {
        const val FORMAT = "stillalive.motion/1"
        val MOTION_CLASSES = listOf("WALKING", "WALKING_UPSTAIRS", "WALKING_DOWNSTAIRS", "STILL")
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): MotionModelFile {
            val model = json.decodeFromString(serializer(), text)
            require(model.format == FORMAT) { "Unsupported model format '${model.format}'" }
            require(model.featureSpecVersion == FeatureSpecV2.VERSION) {
                "Model ${model.modelId} needs feature spec v${model.featureSpecVersion}, the recognizer implements v${FeatureSpecV2.VERSION}"
            }
            require(model.motionClasses == MOTION_CLASSES) { "Unexpected motion classes ${model.motionClasses}" }
            require(model.smootherPriors.size == 6) { "Expected six smoother priors" }
            return model
        }
    }
}

@Serializable
data class MotionVariant(
    val featureNames: List<String>,
    val mean: List<Double>,
    val scale: List<Double>,
    val coef: List<List<Double>>,
    val intercept: List<Double>,
)

/**
 * Algorithm parameters of the recognizer (not health values), mirroring `RecognizerConfig` in
 * `ml/stillalive_ml/recognizer_v2.py`. The cap of presumed sitting is a user setting and passed separately.
 */
@Serializable
data class RecognizerConfig(
    val sitThreshold: Double = 0.5,
    val sitSlope: Double = 25.0,
    val handHold: Double = 0.95,
    val pocketLeave: Int = 2,
    val alignMin: Double = 0.95,
    val floorGyro: Double = 0.01,
    val floorAcc: Double = 0.07,
    val enterWindows: Int = 3,
    val pickupAlign: Double = 0.85,
    val pickupGyro: Double = 0.3,
    val pickupAcc: Double = 0.5,
    val priorMinMs: Long = 15_000,
)

/** softmax(coef · ((x − mean) / scale) + intercept) over the spec-v2 motion features of one variant. */
class MotionClassifier(model: MotionModelFile, withGyro: Boolean) {
    private val select: IntArray
    private val mean: DoubleArray
    private val scale: DoubleArray
    private val coef: Array<DoubleArray>
    private val intercept: DoubleArray

    init {
        val key = if (withGyro) "full" else "acc_only"
        val v = model.variants[key] ?: throw IllegalArgumentException("Model ${model.modelId} has no variant $key")
        val expected = if (withGyro) FeatureSpecV2.MOTION_FULL else FeatureSpecV2.MOTION_ACC_ONLY
        require(v.featureNames == expected) { "Feature names of ${model.modelId}/$key do not match feature spec v2" }
        require(v.coef.size == MotionModelFile.MOTION_CLASSES.size && v.coef.all { it.size == expected.size }) { "Coefficient shape mismatch" }
        val names = FeatureSpecV2.names(withGyro)
        select = expected.map { names.indexOf(it) }.toIntArray()
        mean = v.mean.toDoubleArray()
        scale = v.scale.toDoubleArray()
        coef = Array(v.coef.size) { v.coef[it].toDoubleArray() }
        intercept = v.intercept.toDoubleArray()
    }

    /** P(WALKING, WALKING_UPSTAIRS, WALKING_DOWNSTAIRS, STILL) from the full spec-v2 vector of this variant. */
    fun classify(features: DoubleArray): DoubleArray {
        val z = DoubleArray(select.size) { (features[select[it]] - mean[it]) / scale[it] }
        val logits = DoubleArray(coef.size) { k ->
            var s = intercept[k]
            val row = coef[k]
            for (j in z.indices) s += row[j] * z[j]
            s
        }
        val max = logits.max()
        val e = DoubleArray(logits.size) { exp(logits[it] - max) }
        val sum = e.sum()
        return DoubleArray(e.size) { e[it] / sum }
    }
}
