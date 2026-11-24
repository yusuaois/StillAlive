package com.yusuaois.stillalive.core.ml.v2

import kotlinx.serialization.Serializable

/**
 * A person's calibration of activity recognition v2, stored in the core settings: [sitThreshold] is the |cos| of the
 * long axis below which a still pocketed phone means sitting, [walkingIntensity] in m/s², [at] in epoch ms.
 */
@Serializable
data class PersonalCalibration(
    val sitThreshold: Double,
    val walkingIntensity: Double,
    val standIncl: Double,
    val sitIncl: Double,
    val walkingShare: Double,
    val at: Long,
    val modelId: String,
)

/** Why a calibration failed; a failed calibration changes nothing. */
enum class CalibrationFailure { TOO_FEW_WINDOWS, NO_SEPARATION, NO_WALKING }

/** Outcome of [Calibration.calibrate]: the new calibration or the failure reason. */
sealed interface CalibrationResult {
    data class Ok(val calibration: PersonalCalibration) : CalibrationResult
    data class Failed(val reason: CalibrationFailure) : CalibrationResult
}

/**
 * The calibration protocol (stand 30 s, sit 30 s, walk 40 s; windows in the first 5 s of a step are skipped) and its
 * evaluation, ported from `ml/stillalive_ml/calibration.py` and checked by golden cases.
 */
object Calibration {
    const val STAND_MS = 30_000L
    const val SIT_MS = 30_000L
    const val WALK_MS = 40_000L
    const val SETTLE_MS = 5_000L
    const val MIN_WINDOWS = 8
    const val MIN_SEPARATION = 0.3
    const val MIN_THRESHOLD = 0.2
    const val MAX_THRESHOLD = 0.8
    const val MIN_WALKING_SHARE = 0.6

    fun calibrate(
        standIncl: List<Double>,
        sitIncl: List<Double>,
        walkDyn: List<Double>,
        walkIsWalking: List<Boolean>,
        at: Long,
        modelId: String,
    ): CalibrationResult {
        require(walkDyn.size == walkIsWalking.size)
        if (minOf(standIncl.size, sitIncl.size, walkDyn.size) < MIN_WINDOWS) return CalibrationResult.Failed(CalibrationFailure.TOO_FEW_WINDOWS)
        val s = median(standIncl)
        val t = median(sitIncl)
        if (s - t < MIN_SEPARATION) return CalibrationResult.Failed(CalibrationFailure.NO_SEPARATION)
        val share = walkIsWalking.count { it }.toDouble() / walkIsWalking.size
        if (share < MIN_WALKING_SHARE) return CalibrationResult.Failed(CalibrationFailure.NO_WALKING)
        val threshold = ((s + t) / 2).coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)
        val intensity = median(walkDyn.filterIndexed { i, _ -> walkIsWalking[i] })
        return CalibrationResult.Ok(PersonalCalibration(threshold, intensity, s, t, share, at, modelId))
    }

    /** Median like `numpy.median`: the mean of the two middle values for an even count. */
    fun median(values: List<Double>): Double {
        require(values.isNotEmpty())
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
    }
}
