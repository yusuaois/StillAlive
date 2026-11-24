package com.yusuaois.stillalive.core.sensing.recording

import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.data.MotionFrames
import java.util.Locale
import kotlin.math.abs

/** Phone location labels of recording mode. */
enum class PhoneLocation { POCKET, DESK, HAND }

/** The labels in effect at one moment; `null` = unlabelled. [segment] is the protocol segment (guided recording). */
data class RecordingLabels(val activity: ActivityClass?, val location: PhoneLocation?, val segment: Int? = null) {
    companion object {
        val NONE = RecordingLabels(null, null, null)
    }
}

/** The labels of one frame plus the `transition` mark (within [LabelTimeline.transitionMs] of a label change). */
data class FrameLabels(val labels: RecordingLabels, val transition: Boolean)

/** One label change (sidecar of a free recording). */
data class LabelChange(val at: Long, val labels: RecordingLabels)

/**
 * Labels over time; a change applies from its timestamp on, and frames within [transitionMs] before or after it are
 * marked `transition` (kept but excluded from training). A new change replaces later ones. Thread-safe.
 */
class LabelTimeline(val transitionMs: Long = DEFAULT_TRANSITION_MS) {
    private val changes = ArrayList<LabelChange>()

    @Synchronized
    fun set(at: Long, labels: RecordingLabels) {
        changes.removeAll { it.at >= at }
        if (labels != (changes.lastOrNull()?.labels ?: RecordingLabels.NONE)) changes += LabelChange(at, labels)
    }

    @Synchronized
    fun at(t: Long): RecordingLabels = changes.lastOrNull { it.at <= t }?.labels ?: RecordingLabels.NONE

    @Synchronized
    fun frameAt(t: Long): FrameLabels =
        FrameLabels(at(t), transitionMs > 0 && changes.any { t >= it.at - transitionMs && t < it.at + transitionMs })

    @Synchronized
    fun current(): RecordingLabels = changes.lastOrNull()?.labels ?: RecordingLabels.NONE

    @Synchronized
    fun changes(): List<LabelChange> = changes.toList()

    companion object {
        const val DEFAULT_TRANSITION_MS = 3_000L
    }
}

/**
 * Holds frames back for [holdMs] before they are written, so that a label change made by hand (skip, redo, pause,
 * a tap) can still mark the seconds *before* it as `transition`. Not thread-safe; used under the writer's lock.
 */
class FrameHoldback(private val holdMs: Long) {
    class Pending(val frames: MotionFrames, val stepCounter: Long?, val screenOn: Boolean)

    private val queue = ArrayDeque<Pending>()

    /** Adds a batch and returns the batches that are now old enough to be written. */
    fun push(pending: Pending, now: Long): List<Pending> {
        queue.addLast(pending)
        val ready = ArrayList<Pending>()
        while (queue.isNotEmpty() && queue.first().frames.end <= now - holdMs) ready += queue.removeFirst()
        return ready
    }

    fun drain(): List<Pending> = queue.toList().also { queue.clear() }
}

/**
 * Writes recording-mode CSV (format 3), read by `ml/stillalive_ml/recording.py`. Raw sensor data is written only when
 * the user explicitly enables recording; the caller owns the output (an app-private file).
 */
class RecordingWriter(private val out: Appendable) {

    fun writeHeader() {
        out.append(COLUMNS.joinToString(",")).append('\n')
    }

    var rows: Long = 0
        private set

    fun write(
        frames: MotionFrames,
        stepCounter: Long?,
        screenOn: Boolean,
        activity: ActivityClass?,
        location: PhoneLocation?,
    ) = write(frames, stepCounter, screenOn, labelsAt = { FrameLabels(RecordingLabels(activity, location), false) })

    /**
     * Writes [frames] with the labels and context in effect at each frame's timestamp, also when the sensor hardware
     * delivers the frames seconds later (FIFO batching).
     */
    fun write(
        frames: MotionFrames,
        stepCounter: Long?,
        screenOn: Boolean,
        labelsAt: (Long) -> FrameLabels,
        contextAt: (Long) -> ContextValues = { ContextValues.UNKNOWN },
    ) {
        val sb = StringBuilder(160)
        for (i in 0 until frames.count) {
            val t = frames.timeOf(i)
            val frame = labelsAt(t)
            val ctx = contextAt(t)
            val labels = frame.labels
            require(labels.activity == null || labels.activity in ActivityClass.MODEL_V1) { "Unsupported activity label ${labels.activity}" }
            sb.setLength(0)
            sb.append(t)
            for (axis in 0..2) sb.append(',').append(fixed(frames.acc[i * 3 + axis], 4))
            val gyro = frames.gyro
            for (axis in 0..2) {
                sb.append(',')
                if (gyro != null) sb.append(fixed(gyro[i * 3 + axis], 5))
            }
            sb.append(',').append(stepCounter?.toString() ?: "")
            sb.append(',').append(if (screenOn) '1' else '0')
            sb.append(',').append(labels.activity?.name ?: "")
            sb.append(',').append(labels.location?.name ?: "")
            sb.append(',').append(if (frame.transition) '1' else '0')
            sb.append(',').append(labels.segment?.toString() ?: "")
            sb.append(',').append(flag(ctx.screenUnlocked))
            sb.append(',').append(ctx.screenOnMs?.toString() ?: "")
            sb.append(',').append(flag(ctx.charging))
            sb.append(',').append(flag(ctx.mediaActive))
            sb.append(',').append(ctx.proximityCm?.let { fixed(it, 1) } ?: "")
            sb.append(',').append(ctx.lightLux?.let { fixed(it, 1) } ?: "")
            sb.append(',').append(ctx.vendorPocket?.let { fixed(it, 1) } ?: "")
            sb.append(',').append(flag(ctx.hwStationary))
            out.append(sb).append('\n')
            rows++
        }
    }

    private fun flag(value: Boolean?): String = when (value) {
        null -> ""
        true -> "1"
        false -> "0"
    }

    /** Formats [value] with [places] decimals, without a minus sign for values that round to zero. */
    private fun fixed(value: Float, places: Int): String {
        val s = String.format(Locale.ROOT, "%.${places}f", value)
        return if (s.startsWith("-") && abs(value) < 0.5 * Math.pow(10.0, -places.toDouble())) s.substring(1) else s
    }

    companion object {
        const val FORMAT = "stillalive.recording/3"
        val COLUMNS = listOf(
            "timestamp", "acc_x", "acc_y", "acc_z", "gyro_x", "gyro_y", "gyro_z",
            "step_counter", "screen_on", "label_activity", "label_phone_location", "label_transition", "segment",
            "screen_unlocked", "screen_on_ms", "charging", "media_active", "proximity_cm", "light_lux", "vendor_pocket", "hw_stationary",
        )
    }
}
