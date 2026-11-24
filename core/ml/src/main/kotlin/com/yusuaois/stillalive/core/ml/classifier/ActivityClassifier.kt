package com.yusuaois.stillalive.core.ml.classifier

import com.yusuaois.stillalive.core.model.activity.ActivityClass

/** Feature set a model variant expects: with gyroscope (45 features) or accelerometer only (38). */
enum class ModelVariant(val key: String, val featureCount: Int) {
    FULL("full", 45),
    ACC_ONLY("acc_only", 38),
}

/** Identity of a model: id, feature spec version, variant, class order and training class priors. */
data class ModelInfo(
    val id: String,
    val featureSpecVersion: Int,
    val variant: ModelVariant,
    val classes: List<ActivityClass>,
    val classPriors: DoubleArray,
)

/** Maps a feature vector to class probabilities in [ModelInfo.classes] order. */
interface ActivityClassifier {
    val info: ModelInfo
    fun classify(features: DoubleArray): DoubleArray
}
