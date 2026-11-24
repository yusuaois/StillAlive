package com.yusuaois.stillalive.core.ml

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.ml.features.FeatureExtractorV2
import com.yusuaois.stillalive.core.ml.features.FeatureSpecV2
import com.yusuaois.stillalive.core.ml.v2.Calibration
import com.yusuaois.stillalive.core.ml.v2.CalibrationResult
import com.yusuaois.stillalive.core.ml.v2.MotionClassifier
import com.yusuaois.stillalive.core.ml.v2.MotionModelFile
import com.yusuaois.stillalive.core.ml.v2.PocketRecognizer
import com.yusuaois.stillalive.core.ml.v2.RecognizerContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/**
 * Spec-v2 features, motion model, recognizer decisions over a synthetic sequence and calibration must reproduce the
 * Python implementation (golden file from `ml/export_golden_v2.py`).
 */
class GoldenParityV2Test {

    @Serializable
    data class Golden(
        val featureSpecVersion: Int,
        val modelId: String,
        val featureNames: List<String>,
        val tolerance: Tolerance,
        val cases: List<Case>,
        val sequence: Sequence,
        val calibration: List<CalibrationCase>,
    )

    @Serializable
    data class Tolerance(val relative: Double, val absolute: Double)

    @Serializable
    data class Case(val id: String, val acc: List<List<Double>>, val gyro: List<List<Double>>, val features: List<Double>, val motion: Map<String, List<Double>>)

    @Serializable
    data class Sequence(val presumedCapMs: Long, val withGyro: Boolean, val windows: List<SeqWindow>)

    @Serializable
    data class SeqWindow(val start: Long, val features: List<Double>, val context: Ctx, val expected: Expected)

    @Serializable
    data class Ctx(val proximityNear: Boolean?, val screen: String?, val mediaPlaying: Boolean?, val unlockedEvent: Boolean, val mediaStartEvent: Boolean)

    @Serializable
    data class Expected(
        val placement: String,
        val activityClass: String,
        val posture: String,
        val confidence: Double,
        val offBodySince: Long?,
        val pSit: Double?,
    )

    @Serializable
    data class CalibrationCase(
        val id: String,
        val stand: List<Double>,
        val sit: List<Double>,
        val walkDyn: List<Double>,
        val walking: List<Boolean>,
        val expected: JsonObject,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val golden: Golden = json.decodeFromString(
        Golden.serializer(),
        requireNotNull(javaClass.getResource("/golden_v2.json")) { "golden_v2.json missing" }.readText(),
    )
    private val model = MotionModelFile.parse(File(System.getProperty("stillalive.modelV2File")).readText())
    private val extractor = FeatureExtractorV2()

    @Test
    fun `golden file matches feature spec v2 and the shipped model`() {
        assertThat(golden.featureSpecVersion).isEqualTo(FeatureSpecV2.VERSION)
        assertThat(golden.featureNames).isEqualTo(FeatureSpecV2.FULL)
        assertThat(golden.modelId).isEqualTo(model.modelId)
        assertThat(golden.cases).hasSize(50)
    }

    @Test
    fun `spec v2 features match python`() {
        val failures = mutableListOf<String>()
        for (case in golden.cases) {
            compare(case.id, "full", extractor.extract(flatten(case.acc), flatten(case.gyro)), case.features, failures)
            compare(case.id, "acc_only", extractor.extract(flatten(case.acc), null), case.features.take(FeatureSpecV2.ACC_FEATURES.size), failures)
        }
        assertThat(failures).isEmpty()
    }

    @Test
    fun `motion probabilities match python for both variants`() {
        val full = MotionClassifier(model, withGyro = true)
        val accOnly = MotionClassifier(model, withGyro = false)
        val failures = mutableListOf<String>()
        for (case in golden.cases) {
            val x = case.features.toDoubleArray()
            compare(case.id, "p_full", full.classify(x), case.motion.getValue("full"), failures)
            compare(case.id, "p_acc_only", accOnly.classify(x.copyOfRange(0, FeatureSpecV2.ACC_FEATURES.size)), case.motion.getValue("acc_only"), failures)
        }
        assertThat(failures).isEmpty()
    }

    @Test
    fun `recognizer decides the synthetic sequence like python`() {
        val seq = golden.sequence
        val recognizer = PocketRecognizer(model, presumedCapMs = seq.presumedCapMs)
        val failures = mutableListOf<String>()
        for (w in seq.windows) {
            val c = w.context
            val d = recognizer.update(w.start, w.features.toDoubleArray(), seq.withGyro, RecognizerContext(c.proximityNear, c.screen, c.mediaPlaying, c.unlockedEvent, c.mediaStartEvent))
            val e = w.expected
            val id = "window ${w.start}"
            if (d.placement.name != e.placement) failures += "$id placement ${d.placement} != ${e.placement}"
            if (d.activityClass.name != e.activityClass) failures += "$id class ${d.activityClass} != ${e.activityClass}"
            if (d.posture.name != e.posture) failures += "$id posture ${d.posture} != ${e.posture}"
            if (d.offBodySince != e.offBodySince) failures += "$id offBodySince ${d.offBodySince} != ${e.offBodySince}"
            if (!close(d.confidence, e.confidence)) failures += "$id confidence ${d.confidence} != ${e.confidence}"
            val pSit = e.pSit
            if (pSit == null) { if (!d.pSit.isNaN()) failures += "$id pSit ${d.pSit} != NaN" } else if (!close(d.pSit, pSit)) failures += "$id pSit ${d.pSit} != $pSit"
        }
        assertThat(failures).isEmpty()
        val classes = seq.windows.map { it.expected.activityClass }.toSet()
        assertThat(classes).containsAtLeast("SITTING", "STANDING", "WALKING", "PRESUMED_SITTING", "OFF_BODY")
    }

    @Test
    fun `calibration matches python`() {
        for (c in golden.calibration) {
            val result = Calibration.calibrate(c.stand, c.sit, c.walkDyn, c.walking, at = 0L, modelId = model.modelId)
            val ok = c.expected.getValue("ok").jsonPrimitive.boolean
            if (ok) {
                assertThat(result).isInstanceOf(CalibrationResult.Ok::class.java)
                val cal = (result as CalibrationResult.Ok).calibration
                assertThat(close(cal.sitThreshold, c.expected.getValue("sitThreshold").jsonPrimitive.double)).isTrue()
                assertThat(close(cal.walkingIntensity, c.expected.getValue("walkingIntensity").jsonPrimitive.double)).isTrue()
            } else {
                assertThat(result).isInstanceOf(CalibrationResult.Failed::class.java)
                assertThat((result as CalibrationResult.Failed).reason.name.lowercase()).isEqualTo(c.expected.getValue("reason").jsonPrimitive.content)
            }
        }
    }

    private fun close(a: Double, e: Double) = abs(a - e) <= max(golden.tolerance.absolute, golden.tolerance.relative * abs(e))

    private fun compare(id: String, what: String, actual: DoubleArray, expected: List<Double>, failures: MutableList<String>) {
        assertThat(actual.size).isEqualTo(expected.size)
        for (i in expected.indices) {
            if (!close(actual[i], expected[i])) {
                val name = if (what.startsWith("p_")) MotionModelFile.MOTION_CLASSES[i] else FeatureSpecV2.FULL[i]
                failures += "$id $what[$name]: kotlin=${actual[i]} python=${expected[i]}"
            }
        }
    }

    private fun flatten(rows: List<List<Double>>) = DoubleArray(rows.size * 3) { rows[it / 3][it % 3] }
}
