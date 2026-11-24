package com.yusuaois.stillalive.core.ml

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.ml.classifier.LogRegClassifier
import com.yusuaois.stillalive.core.ml.classifier.LogRegModelFile
import com.yusuaois.stillalive.core.ml.classifier.ModelVariant
import com.yusuaois.stillalive.core.ml.features.FeatureExtractor
import com.yusuaois.stillalive.core.ml.features.FeatureSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/**
 * Kotlin feature extraction and classifier must reproduce the Python implementation (golden vectors from
 * `ml/export_golden.py`) within relative error 1e-4, absolute 1e-6 near zero.
 */
class GoldenParityTest {

    @Serializable
    data class Golden(
        val featureSpecVersion: Int,
        val modelId: String,
        val classes: List<String>,
        val featureNames: List<String>,
        val tolerance: Tolerance,
        val cases: List<Case>,
    )

    @Serializable
    data class Tolerance(val relative: Double, val absolute: Double)

    @Serializable
    data class Case(
        val id: String,
        val label: String,
        val acc: List<List<Double>>,
        val gyro: List<List<Double>>,
        val features: List<Double>,
        val probabilities: Map<String, List<Double>>,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val golden: Golden = json.decodeFromString(
        Golden.serializer(),
        requireNotNull(javaClass.getResource("/golden.json")) { "golden.json missing" }.readText(),
    )
    private val model = LogRegModelFile.parse(File(System.getProperty("stillalive.modelFile")).readText())
    private val extractor = FeatureExtractor()

    @Test
    fun `golden file matches the implemented feature spec and the shipped model`() {
        assertThat(golden.featureSpecVersion).isEqualTo(FeatureSpec.VERSION)
        assertThat(golden.featureNames).isEqualTo(FeatureSpec.FULL)
        assertThat(golden.modelId).isEqualTo(model.modelId)
        assertThat(golden.classes).isEqualTo(model.classes)
        assertThat(golden.cases).hasSize(50)
    }

    @Test
    fun `features match python for every golden case`() {
        val failures = mutableListOf<String>()
        for (case in golden.cases) {
            val full = extractor.extract(flatten(case.acc), flatten(case.gyro))
            val accOnly = extractor.extract(flatten(case.acc), null)
            compare(case.id, "full", full, case.features, failures)
            compare(case.id, "acc_only", accOnly, case.features.take(FeatureSpec.ACC_FEATURES.size), failures)
        }
        assertThat(failures).isEmpty()
    }

    @Test
    fun `probabilities match python for both model variants`() {
        val full = LogRegClassifier(model, ModelVariant.FULL)
        val accOnly = LogRegClassifier(model, ModelVariant.ACC_ONLY)
        val failures = mutableListOf<String>()
        for (case in golden.cases) {
            val features = extractor.extract(flatten(case.acc), flatten(case.gyro))
            compare(case.id, "p_full", full.classify(features), case.probabilities.getValue("full"), failures)
            val accFeatures = features.copyOfRange(0, FeatureSpec.ACC_FEATURES.size)
            compare(case.id, "p_acc_only", accOnly.classify(accFeatures), case.probabilities.getValue("acc_only"), failures)
        }
        assertThat(failures).isEmpty()
    }

    private fun compare(id: String, what: String, actual: DoubleArray, expected: List<Double>, failures: MutableList<String>) {
        assertThat(actual.size).isEqualTo(expected.size)
        for (i in expected.indices) {
            val e = expected[i]
            val a = actual[i]
            val allowed = max(golden.tolerance.absolute, golden.tolerance.relative * abs(e))
            if (abs(a - e) > allowed) {
                val name = if (what.startsWith("p_")) golden.classes[i] else FeatureSpec.FULL[i]
                failures += "$id $what[$name]: kotlin=$a python=$e"
            }
        }
    }

    private fun flatten(rows: List<List<Double>>) = DoubleArray(rows.size * 3) { rows[it / 3][it % 3] }
}
