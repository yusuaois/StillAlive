package com.yusuaois.stillalive.core.ml.classifier

import com.yusuaois.stillalive.core.ml.features.FeatureSpec
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.exp

/** Model file in format `stillalive.logreg/1`; training and evaluation blocks are ignored. */
@Serializable
data class LogRegModelFile(
    val format: String,
    val modelId: String,
    val featureSpecVersion: Int,
    val classes: List<String>,
    val classPriors: List<Double>,
    val variants: Map<String, LogRegVariant>,
) {
    companion object {
        const val FORMAT = "stillalive.logreg/1"
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): LogRegModelFile {
            val model = json.decodeFromString(serializer(), text)
            require(model.format == FORMAT) { "Unsupported model format '${model.format}'" }
            require(model.featureSpecVersion == FeatureSpec.VERSION) {
                "Model ${model.modelId} needs feature spec v${model.featureSpecVersion}, the app implements v${FeatureSpec.VERSION}"
            }
            return model
        }
    }
}

@Serializable
data class LogRegVariant(
    val featureNames: List<String>,
    val mean: List<Double>,
    val scale: List<Double>,
    val coef: List<List<Double>>,
    val intercept: List<Double>,
)

/** z-score standardisation + multinomial logistic regression: softmax(coef · ((x − mean) / scale) + intercept). */
class LogRegClassifier(model: LogRegModelFile, variant: ModelVariant) : ActivityClassifier {

    private val mean: DoubleArray
    private val scale: DoubleArray
    private val coef: Array<DoubleArray>
    private val intercept: DoubleArray

    override val info: ModelInfo

    init {
        val v = model.variants[variant.key] ?: throw IllegalArgumentException("Model ${model.modelId} has no variant ${variant.key}")
        val expectedNames = if (variant == ModelVariant.FULL) FeatureSpec.FULL else FeatureSpec.ACC_FEATURES
        require(v.featureNames == expectedNames) { "Feature names of ${model.modelId}/${variant.key} do not match the feature spec" }
        require(v.coef.size == model.classes.size && v.coef.all { it.size == expectedNames.size }) { "Coefficient shape mismatch" }
        mean = v.mean.toDoubleArray()
        scale = v.scale.toDoubleArray()
        coef = Array(v.coef.size) { v.coef[it].toDoubleArray() }
        intercept = v.intercept.toDoubleArray()
        info = ModelInfo(
            id = model.modelId,
            featureSpecVersion = model.featureSpecVersion,
            variant = variant,
            classes = model.classes.map(ActivityClass::valueOf),
            classPriors = model.classPriors.toDoubleArray(),
        )
    }

    override fun classify(features: DoubleArray): DoubleArray {
        require(features.size == mean.size) { "Expected ${mean.size} features, got ${features.size}" }
        val z = DoubleArray(features.size) { (features[it] - mean[it]) / scale[it] }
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
