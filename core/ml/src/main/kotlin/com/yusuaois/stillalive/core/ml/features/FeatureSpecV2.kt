package com.yusuaois.stillalive.core.ml.features

/**
 * Feature specification v2, mirroring `ml/stillalive_ml/features_v2.py`: the orientation-free v1 features plus
 * `incl_long` = |g_y| / |g| and `grav_align` = max |g_i| / |g|. 23 features with gyroscope, 19 without.
 */
object FeatureSpecV2 {
    const val VERSION = 2

    val MOTION_ACC: List<String> = listOf(
        "acc_mag_std", "acc_mag_iqr", "dyn_mag_mean", "dyn_mag_std", "dyn_mag_max", "jerk_mag_mean", "jerk_mag_std",
        "fft_dom_freq", "fft_dom_ratio", "fft_band1", "fft_band2", "fft_band3", "fft_band4", "fft_band5", "fft_entropy",
        "fft_log_power", "mag_cross_rate",
    )

    val GEOMETRY: List<String> = listOf("incl_long", "grav_align")
    val MOTION_GYRO: List<String> = listOf("gyro_mag_mean", "gyro_mag_std", "gyro_mag_max", "gyro_mag_p90")

    val ACC_FEATURES: List<String> = MOTION_ACC + GEOMETRY
    val FULL: List<String> = ACC_FEATURES + MOTION_GYRO

    val MOTION_FULL: List<String> = MOTION_ACC + MOTION_GYRO
    val MOTION_ACC_ONLY: List<String> = MOTION_ACC

    fun names(withGyro: Boolean): List<String> = if (withGyro) FULL else ACC_FEATURES

    init {
        check(ACC_FEATURES.size == 19 && FULL.size == 23)
        check(MOTION_ACC.all { it in FeatureSpec.ACC_FEATURES } && MOTION_GYRO.all { it in FeatureSpec.GYRO_FEATURES })
    }
}

/**
 * Computes spec-v2 features for one window: a selection of the v1 values plus the two geometry values derived from
 * the v1 gravity unit vector (zeros when |g| < 1e-9). Not thread-safe; use one instance per pipeline.
 */
class FeatureExtractorV2 {
    private val v1 = FeatureExtractor()
    private val accIndex = FeatureSpecV2.MOTION_ACC.map { FeatureSpec.ACC_FEATURES.indexOf(it) }.toIntArray()
    private val gyroIndex = FeatureSpecV2.MOTION_GYRO.map { FeatureSpec.ACC_FEATURES.size + FeatureSpec.GYRO_FEATURES.indexOf(it) }.toIntArray()
    private val gx = FeatureSpec.ACC_FEATURES.indexOf("grav_x")

    fun extract(acc: DoubleArray, gyro: DoubleArray? = null): DoubleArray {
        val base = v1.extract(acc, gyro)
        val out = DoubleArray(FeatureSpecV2.names(gyro != null).size)
        var o = 0
        for (i in accIndex) out[o++] = base[i]
        val ux = kotlin.math.abs(base[gx])
        val uy = kotlin.math.abs(base[gx + 1])
        val uz = kotlin.math.abs(base[gx + 2])
        out[o++] = uy
        out[o++] = maxOf(ux, uy, uz)
        if (gyro != null) for (i in gyroIndex) out[o++] = base[i]
        check(o == out.size)
        return out
    }
}
