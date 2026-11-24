package com.yusuaois.stillalive.core.ml.features

/**
 * Feature specification v1, mirroring `ml/stillalive_ml/features.py`, which is the source of truth.
 * Any change there requires a new [VERSION], a retrained model and new golden vectors.
 */
object FeatureSpec {
    const val VERSION = 1
    const val WINDOW = 128
    const val HOP = 64
    const val SAMPLE_RATE_HZ = 50.0
    const val EPS_STD = 1e-9
    const val EPS_POWER = 1e-12

    /** Inclusive rfft bin ranges of the five relative band powers. */
    val BANDS: List<IntRange> = listOf(1..2, 3..5, 6..8, 9..15, 16..64)

    val ACC_FEATURES: List<String> = listOf(
        "acc_mag_mean", "acc_mag_std", "acc_mag_min", "acc_mag_max",
        "acc_mag_p10", "acc_mag_p25", "acc_mag_p50", "acc_mag_p75", "acc_mag_p90", "acc_mag_iqr",
        "grav_x", "grav_y", "grav_z", "pitch", "roll", "grav_mag",
        "dyn_mag_mean", "dyn_mag_std", "dyn_mag_max", "dyn_x_std", "dyn_y_std", "dyn_z_std", "dyn_sma",
        "jerk_mag_mean", "jerk_mag_std",
        "corr_xy", "corr_xz", "corr_yz",
        "fft_dom_freq", "fft_dom_ratio", "fft_band1", "fft_band2", "fft_band3", "fft_band4", "fft_band5",
        "fft_entropy", "fft_log_power", "mag_cross_rate",
    )

    val GYRO_FEATURES: List<String> = listOf(
        "gyro_mag_mean", "gyro_mag_std", "gyro_mag_max", "gyro_mag_p90",
        "gyro_x_std", "gyro_y_std", "gyro_z_std",
    )

    val FULL: List<String> = ACC_FEATURES + GYRO_FEATURES

    init {
        check(ACC_FEATURES.size == 38 && GYRO_FEATURES.size == 7)
    }
}
