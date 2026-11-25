package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.datahub.DataHub
import com.yusuaois.stillalive.core.model.data.ClassProbabilities
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.data.MotionFrames
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StreamId
import com.yusuaois.stillalive.core.sensing.pipeline.SensingPipeline
import com.yusuaois.stillalive.core.sensing.pipeline.WindowResult
import com.yusuaois.stillalive.core.sensing.resample.Resampler
import com.yusuaois.stillalive.core.sensing.source.SensorBatch
import com.yusuaois.stillalive.core.sensing.source.SensorChannel
import com.yusuaois.stillalive.core.sensing.steps.StepDetector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Receives the resampled frames while recording mode is on; only then are raw sensor data written to files. */
fun interface FrameTap {
    fun onFrames(frames: MotionFrames, stepCounter: Long?, screenOn: Boolean)
}

/**
 * Sensor batches to [Resampler] (50 Hz grid), [SensingPipeline] and [ActivityRecorder]; call from one coroutine at a time.
 * A frame gap over [statusGapMs] closes the sensing and activity segments. Steps go into 5 s buckets: hardware counter,
 * software [StepDetector] (also `core.activity.steps` without a hardware counter) and hardware step detector.
 */
class SensingBridge(
    private val pipelineFactory: () -> SensingPipeline,
    private val recorder: ActivityRecorder,
    private val hub: DataHub,
    private val statusGapMs: Long = 5_000,
) {
    private var pipelineOrNull: SensingPipeline? = null
    private val pipeline: SensingPipeline get() = pipelineOrNull ?: pipelineFactory().also { pipelineOrNull = it }
    private var resampler: Resampler? = null
    private var lastFrameEnd: Long? = null
    private val latestWindow = MutableStateFlow<WindowResult?>(null)

    private var lastStepCounter: Long? = null
    private var screenOn = true
    private var hardwareSteps = false
    private val stepDetector = StepDetector()
    private val stepsOut = StepBuckets(CoreIds.STEPS)
    private val softwareOut = StepBuckets(CoreIds.STEPS_SOFTWARE)
    private val detectorOut = StepBuckets(CoreIds.STEPS_DETECTOR)

    @Volatile
    var frameTap: FrameTap? = null

    val latest: StateFlow<WindowResult?> = latestWindow.asStateFlow()

    /** A source is attached: prepares resampling and reports missing channels as `core.sensing.degraded`. */
    suspend fun begin(channels: Set<SensorChannel>, unavailable: Map<SensorChannel, String>, at: Long) {
        resampler = Resampler(gyroExpected = SensorChannel.GYRO in channels)
        hardwareSteps = SensorChannel.STEPS in channels
        for ((channel, reason) in unavailable) {
            hub.appendEvent(
                Event(
                    type = CoreIds.SENSING_DEGRADED, at = at, source = PluginId.CORE,
                    payload = buildJsonObject {
                        put("channel", channel.name)
                        put("reason", reason)
                    },
                ),
            )
        }
    }

    suspend fun accept(batch: SensorBatch) {
        when (batch) {
            is SensorBatch.Frames -> accept(batch.frames)
            is SensorBatch.RawMotion -> {
                val r = resampler ?: Resampler(gyroExpected = false).also { resampler = it }
                for (frames in r.push(batch)) accept(frames)
            }
            is SensorBatch.Steps -> steps(batch.at, batch.cumulative)
            is SensorBatch.StepDetected -> {
                detectorOut.add(batch.at, 1)
                detectorOut.advance(batch.at, ::push)
            }
            is SensorBatch.DeviceState -> when (batch.channel) {
                SensorChannel.SCREEN -> {
                    screenOn = batch.value != "OFF"
                    pipeline.onContext(batch.channel, batch.at, batch.value)
                    hub.setState(CoreIds.SCREEN, batch.value, batch.at)
                }
                SensorChannel.PROXIMITY -> pipeline.onContext(batch.channel, batch.at, batch.value)
                SensorChannel.CHARGING -> hub.setState(CoreIds.CHARGING, batch.value, batch.at)
                SensorChannel.CALL -> hub.setState(CoreIds.CALL, batch.value, batch.at)
                SensorChannel.MEDIA -> {
                    pipeline.onContext(batch.channel, batch.at, batch.value)
                    hub.setState(CoreIds.MEDIA, batch.value, batch.at)
                }
                SensorChannel.HEADSET -> hub.setState(CoreIds.HEADSET, batch.value, batch.at)
                SensorChannel.BATTERY -> batch.value.toDoubleOrNull()?.let { hub.pushPoint(MetricPoint(CoreIds.BATTERY, batch.at, it)) }
                else -> Unit
            }
        }
    }

    suspend fun accept(frames: MotionFrames) {
        if (frames.count == 0) return
        val previousEnd = lastFrameEnd
        if (previousEnd != null && frames.t0 - previousEnd > statusGapMs) {
            recorder.stop(previousEnd)
            pipeline.reset()
            stepDetector.reset()
        }
        lastFrameEnd = frames.end
        frameTap?.onFrames(frames, lastStepCounter, screenOn)
        detectSteps(frames)
        for (window in pipeline.accept(frames)) {
            hub.publish(PROBABILITIES, window.probabilities)
            recorder.record(
                at = window.at, activityClass = window.activityClass, posture = window.posture, confidence = window.confidence.toFloat(),
                updatedAt = window.end, placement = window.placement?.name,
            )
            latestWindow.value = window
        }
    }

    /** The source ended or the session stops: closes segments at [at], flushes the step buckets, forgets history. */
    suspend fun stop(at: Long) {
        for (out in listOf(stepsOut, softwareOut, detectorOut)) out.flush(::push)
        recorder.stop(lastFrameEnd?.let { minOf(it, at) } ?: at)
        pipelineOrNull?.reset()
        stepDetector.reset()
        resampler = null
        lastFrameEnd = null
        lastStepCounter = null
    }

    private suspend fun detectSteps(frames: MotionFrames) {
        val acc = frames.acc
        for (i in 0 until frames.count) {
            val found = stepDetector.push(frames.timeOf(i), acc[i * 3].toDouble(), acc[i * 3 + 1].toDouble(), acc[i * 3 + 2].toDouble())
            for (t in found) {
                softwareOut.add(t, 1)
                if (!hardwareSteps) stepsOut.add(t, 1)
            }
        }
        softwareOut.advance(frames.end - SOFTWARE_LATENESS_MS, ::push)
        stepsOut.advance(if (hardwareSteps) frames.end else frames.end - SOFTWARE_LATENESS_MS, ::push)
        detectorOut.advance(frames.end, ::push)
    }

    private suspend fun push(point: MetricPoint) = hub.pushPoint(point)

    /** Turns the cumulative hardware counter (steps since boot) into deltas; a smaller value means it was reset. */
    private suspend fun steps(at: Long, cumulative: Long) {
        val previous = lastStepCounter
        lastStepCounter = cumulative
        val delta = when {
            previous == null -> 0L
            cumulative >= previous -> cumulative - previous
            else -> cumulative
        }
        stepsOut.add(at, delta)
        stepsOut.advance(at, ::push)
    }

    companion object {
        const val STEP_BUCKET_MS = 5_000L
        private val SOFTWARE_LATENESS_MS = StepDetector.CONFIRM_STEPS * StepDetector.MAX_INTERVAL_MS
        private val PROBABILITIES = StreamId<ClassProbabilities>(CoreIds.STREAM_PROBABILITIES)
    }
}

/**
 * Sums steps into [SensingBridge.STEP_BUCKET_MS] buckets (aligned to the epoch, so also to local minutes) and pushes
 * each bucket as one point of [metric] at its start once [advance] has passed its end. A late step for a bucket already
 * pushed becomes a second point with the same time, so the SUM stays right.
 */
internal class StepBuckets(private val metric: MetricId) {
    private val open = java.util.TreeMap<Long, Long>()

    fun add(at: Long, steps: Long) {
        if (steps <= 0) return
        open.merge(at - Math.floorMod(at, SensingBridge.STEP_BUCKET_MS), steps, Long::plus)
    }

    /** Pushes every bucket that ends at or before [now]. */
    suspend fun advance(now: Long, push: suspend (MetricPoint) -> Unit) {
        while (open.isNotEmpty()) {
            val start = open.firstKey()
            if (start + SensingBridge.STEP_BUCKET_MS > now) return
            push(MetricPoint(metric, start, open.remove(start)!!.toDouble()))
        }
    }

    suspend fun flush(push: suspend (MetricPoint) -> Unit) {
        while (open.isNotEmpty()) open.pollFirstEntry()!!.let { (start, steps) -> push(MetricPoint(metric, start, steps.toDouble())) }
    }
}
