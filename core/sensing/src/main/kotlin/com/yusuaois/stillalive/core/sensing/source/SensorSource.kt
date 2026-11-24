package com.yusuaois.stillalive.core.sensing.source

import com.yusuaois.stillalive.core.model.data.MotionFrames
import kotlinx.coroutines.flow.Flow

/**
 * Channels a source can deliver. STEPS is the cumulative hardware counter; device states arrive on change, e.g.
 * PROXIMITY `NEAR`/`FAR`, BATTERY as a fraction 0–1, CALL from the audio mode (`IDLE`, `RINGING`, `IN_CALL`).
 */
enum class SensorChannel {
    ACC, GYRO,
    STEPS,
    STEP_DETECTOR,
    SCREEN, CHARGING,
    PROXIMITY,
    BATTERY,
    CALL,
    MEDIA,
    HEADSET,
}

/** Pairs a monotonic sensor timestamp with epoch time: epoch = epochMs + (tNanos − elapsedNanos) / 1e6. */
data class TimeAnchor(val epochMs: Long, val elapsedNanos: Long) {
    fun toEpochMs(tNanos: Long): Double = epochMs + (tNanos - elapsedNanos) / 1_000_000.0
}

/** Columnar batches — one object per batch, never one per sample. */
sealed interface SensorBatch {
    /** Raw samples on the monotonic sensor time base; need resampling. `xyz` is interleaved. */
    class RawMotion(val channel: SensorChannel, val tNanos: LongArray, val xyz: FloatArray, val anchor: TimeAnchor) : SensorBatch {
        init {
            require(channel == SensorChannel.ACC || channel == SensorChannel.GYRO)
            require(xyz.size == tNanos.size * 3)
        }
    }

    /** Frames already on the 50 Hz grid (replay). */
    class Frames(val frames: MotionFrames) : SensorBatch

    data class Steps(val at: Long, val cumulative: Long) : SensorBatch

    /** One step reported by the hardware step detector. */
    data class StepDetected(val at: Long) : SensorBatch

    data class DeviceState(val channel: SensorChannel, val at: Long, val value: String) : SensorBatch
}

/**
 * A source of sensor batches: the [channels] it can deliver now and the [unavailable] ones with a reason
 * (`no_sensor`, `permission_denied`), reported as `core.sensing.degraded`.
 */
interface SensorSource {
    val id: String

    val channels: Set<SensorChannel>

    val unavailable: Map<SensorChannel, String> get() = emptyMap()

    /** Returns a cold flow of batches; cancelling the collector stops the sensors. */
    fun start(): Flow<SensorBatch>
}
