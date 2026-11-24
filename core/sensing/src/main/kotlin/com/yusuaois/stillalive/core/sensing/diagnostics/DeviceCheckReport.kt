package com.yusuaois.stillalive.core.sensing.diagnostics

import kotlinx.serialization.Serializable

/** One entry of the Android sensor list. `maxRateHz` = 1 / minDelay (null for on-change and one-shot sensors). */
@Serializable
data class SensorEntry(
    val type: Int,
    val typeName: String,
    val name: String,
    val vendor: String,
    val version: Int,
    val reportingMode: String,
    val wakeUp: Boolean,
    val maxRateHz: Double?,
    val minDelayUs: Int,
    val maxDelayUs: Int,
    val fifoMaxEvents: Int,
    val fifoReservedEvents: Int,
    val resolution: Float,
    val maximumRange: Float,
    val powerMa: Float,
)

@Serializable
data class DeviceInfo(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val device: String,
    val androidRelease: String,
    val sdk: Int,
    val buildDisplay: String,
    val buildIncremental: String,
    val securityPatch: String,
)

/**
 * Background-execution state: battery optimisation, battery saver, the user's "restricted" background setting and the
 * app-standby bucket. Vendor switches (auto-start, "allow background activity") have no public API.
 */
@Serializable
data class PowerInfo(
    val ignoringBatteryOptimizations: Boolean,
    val powerSaveMode: Boolean,
    val backgroundRestricted: Boolean?,
    val standbyBucket: String?,
    val deviceIdle: Boolean,
    val interactive: Boolean,
)

/**
 * Sampling test of the motion sensors as registered by `AndroidSensorSource`; with [wakeLockHeld] it measures the
 * sensors, not the CPU going to sleep (that is the long-run test).
 */
@Serializable
data class MotionTest(
    val startedAt: Long,
    val durationS: Double,
    val samplingPeriodUs: Int,
    val maxReportLatencyUs: Int,
    val screenOnAtStart: Boolean,
    val wakeLockHeld: Boolean,
    val acc: SamplingStats?,
    val gyro: SamplingStats?,
)

/** One step-counter event of the step test: seconds since the start (sensor time, arrival) and the cumulative value. */
@Serializable
data class StepCounterSample(val tS: Double, val arrivalS: Double, val value: Long)

/** Step sensor test: latency statistics and the raw counter and detector timelines (seconds since the start). */
@Serializable
data class StepTest(
    val startedAt: Long,
    val samplingPeriodUs: Int,
    val maxReportLatencyUs: Int,
    val wakeLockHeld: Boolean,
    val stats: StepLatencyStats,
    val counterEvents: List<StepCounterSample> = emptyList(),
    val detectorTimesS: List<Double>? = null,
)

/** Device check, exported as `diagnostics/device-check-<yyyyMMdd-HHmmss>.json`. */
@Serializable
data class DeviceCheckReport(
    val format: String = FORMAT,
    val createdAt: Long,
    val zone: String,
    val appVersion: String,
    val device: DeviceInfo,
    val hasAccelerometer: Boolean,
    val hasGyroscope: Boolean,
    val hasStepCounter: Boolean,
    val hasStepDetector: Boolean,
    val hasWakeUpAccelerometer: Boolean,
    val power: PowerInfo,
    val motionTest: MotionTest? = null,
    val stepTest: StepTest? = null,
    val sensors: List<SensorEntry>,
) {
    companion object {
        const val FORMAT = "stillalive.device-check/1"
    }
}

/** Long-run test, exported as `diagnostics/longrun-<yyyyMMdd-HHmmss>.json`. */
@Serializable
data class LongRunReport(
    val format: String = FORMAT,
    val device: DeviceInfo,
    val appVersion: String,
    val zone: String,
    val summary: LongRunSummary,
    val samples: List<HeartbeatSample>,
) {
    companion object {
        const val FORMAT = "stillalive.longrun/1"
    }
}
