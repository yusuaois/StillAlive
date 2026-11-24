package com.yusuaois.stillalive.core.sensing.pipeline

import com.yusuaois.stillalive.core.ml.v2.Calibration
import com.yusuaois.stillalive.core.ml.v2.CalibrationFailure
import com.yusuaois.stillalive.core.ml.v2.CalibrationResult
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.sensing.recording.PhoneLocation
import com.yusuaois.stillalive.core.sensing.recording.ProtocolSegment
import com.yusuaois.stillalive.core.sensing.recording.ProtocolStep
import com.yusuaois.stillalive.core.sensing.recording.RecordingProtocol
import com.yusuaois.stillalive.core.sensing.recording.SegmentStatus

/**
 * Calibration of activity recognition v2: stand, sit and walk with the phone in the front trouser pocket, guided by
 * the protocol runner's speech and vibration cues. Raw data is not written to a file; only the result is stored.
 */
object CalibrationProtocol {
    private fun t(en: String, de: String, zh: String) = LocalizedText.of(en, de, zh)

    val protocol = RecordingProtocol(
        id = "calibration",
        name = t("Calibration (about 2 min)", "Kalibrierung (etwa 2 min)", "校准（约 2 分钟）"),
        description = t(
            "Stand, sit and walk with the phone in your front trouser pocket, so that StillAlive learns your thigh angle.",
            "Stehen, sitzen und gehen mit dem Handy in der vorderen Hosentasche, damit StillAlive deinen Oberschenkelwinkel lernt.",
            "把手机放在前裤兜里，依次站、坐、走，让 StillAlive 学习你的大腿角度。",
        ),
        transitionSeconds = 0,
        steps = listOf(
            ProtocolStep(
                "stand", ActivityClass.STANDING, PhoneLocation.POCKET, seconds = seconds(Calibration.STAND_MS),
                instruction = t("Phone in the front trouser pocket. Stand still.", "Handy in die vordere Hosentasche. Ruhig stehen.", "手机放在前裤兜里。站着不动。"),
                title = t("Stand still", "Ruhig stehen", "站着不动"), prepareSeconds = LEAD_IN_SECONDS,
            ),
            ProtocolStep(
                "sit", ActivityClass.SITTING, PhoneLocation.POCKET, seconds = seconds(Calibration.SIT_MS),
                instruction = t("Sit down and stay seated.", "Hinsetzen und sitzen bleiben.", "坐下并保持坐着。"),
                title = t("Sit down", "Hinsetzen", "坐下"), prepareSeconds = LEAD_IN_SECONDS,
            ),
            ProtocolStep(
                "walk", ActivityClass.WALKING, PhoneLocation.POCKET, seconds = seconds(Calibration.WALK_MS),
                instruction = t("Stand up and walk at your normal pace.", "Aufstehen und im normalen Tempo gehen.", "站起来，以平常的速度走路。"),
                title = t("Walk", "Gehen", "走路"), prepareSeconds = LEAD_IN_SECONDS,
            ),
        ),
    )

    private const val LEAD_IN_SECONDS = 5
    private fun seconds(measureMs: Long) = ((Calibration.SETTLE_MS + measureMs) / 1000).toInt()

    /**
     * Calibrates from the protocol segments and the spec-v2 windows inside [segment start + settle, segment end] of
     * each step's completed segment. Fails like [Calibration.calibrate], also when a step is missing or not spec v2.
     */
    fun evaluate(segments: List<ProtocolSegment>, windows: List<WindowResult>, at: Long, modelId: String): CalibrationResult {
        fun windowsOf(step: String): List<WindowResult> {
            val seg = segments.lastOrNull { it.stepId == step && it.status == SegmentStatus.COMPLETED } ?: return emptyList()
            val end = seg.end ?: return emptyList()
            return windows.filter { it.start >= seg.start + Calibration.SETTLE_MS && it.end <= end && "incl_long" in it.featureNames }
        }
        val stand = windowsOf("stand")
        val sit = windowsOf("sit")
        val walk = windowsOf("walk")
        if (minOf(stand.size, sit.size, walk.size) == 0) return CalibrationResult.Failed(CalibrationFailure.TOO_FEW_WINDOWS)
        fun List<WindowResult>.feature(name: String) = map { it.features[it.featureNames.indexOf(name)] }
        val walking = walk.map { w ->
            val p = w.probabilities.probabilities
            maxOf(p[0], p[1], p[2]) > p[3] + p[4] + p[5]
        }
        return Calibration.calibrate(stand.feature("incl_long"), sit.feature("incl_long"), walk.feature("dyn_mag_mean"), walking, at, modelId)
    }
}
