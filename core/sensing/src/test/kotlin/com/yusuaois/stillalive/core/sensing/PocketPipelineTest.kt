package com.yusuaois.stillalive.core.sensing

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.ml.v2.CalibrationFailure
import com.yusuaois.stillalive.core.ml.v2.CalibrationResult
import com.yusuaois.stillalive.core.ml.v2.Placement
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.data.MotionFrames
import com.yusuaois.stillalive.core.sensing.pipeline.CalibrationProtocol
import com.yusuaois.stillalive.core.sensing.pipeline.PocketPipeline
import com.yusuaois.stillalive.core.sensing.pipeline.RecognitionSettings
import com.yusuaois.stillalive.core.sensing.pipeline.WindowResult
import com.yusuaois.stillalive.core.sensing.recording.PhoneLocation
import com.yusuaois.stillalive.core.sensing.recording.ProtocolSegment
import com.yusuaois.stillalive.core.sensing.recording.SegmentStatus
import com.yusuaois.stillalive.core.sensing.source.SensorChannel
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Activity recognition v2 as the live session runs it: frames and device states through [PocketPipeline], covering
 * the context handling (proximity, unlock, media) and calibration; decisions are checked by `GoldenParityV2Test`.
 */
class PocketPipelineTest {
    private val rng = Random(7)
    private var t = 1_800_000_000_000L

    private fun unit(x: Double, y: Double, z: Double): DoubleArray = sqrt(x * x + y * y + z * z).let { doubleArrayOf(x / it, y / it, z / it) }

    /** [seconds] of frames: gravity along [g], noise [accNoise] / [gyroNoise], walking bounce if [walk]. */
    private fun frames(seconds: Int, g: DoubleArray, accNoise: Double, gyroNoise: Double, walk: Boolean = false): MotionFrames {
        val n = seconds * 50
        val acc = FloatArray(n * 3)
        val gyro = FloatArray(n * 3)
        for (i in 0 until n) {
            val time = i / 50.0
            val bounce = if (walk) 3.0 * sin(2 * PI * 1.8 * time) + 1.2 * sin(2 * PI * 3.6 * time + 0.5) else 0.0
            for (a in 0..2) {
                acc[i * 3 + a] = ((9.80665 + bounce) * g[a] + rng.nextDouble(-1.0, 1.0) * accNoise * 1.7).toFloat()
                gyro[i * 3 + a] = (rng.nextDouble(-1.0, 1.0) * gyroNoise * 1.7 + if (walk) 1.2 * sin(2 * PI * 0.9 * time) else 0.0).toFloat()
            }
        }
        return MotionFrames(t, n, acc, gyro).also { t += n * MotionFrames.PERIOD_MS }
    }

    private val sitting = unit(0.10, 0.25, 0.95)
    private val standing = unit(0.05, 0.97, 0.20)
    private val flat = unit(0.0, 0.0, 1.0)

    private fun pipeline(threshold: Double? = null) = PocketPipeline(
        TestAssets.modelV2,
        object : RecognitionSettings {
            override val sitThreshold = threshold
            override val presumedCapMs = 60_000L
        },
    )

    @Test
    fun `pocket postures, a put-down after standing, and an unlock that makes it presumed sitting`() {
        val p = pipeline()
        p.onContext(SensorChannel.PROXIMITY, t, "NEAR")
        p.onContext(SensorChannel.SCREEN, t, "OFF")
        val sit = p.accept(frames(30, sitting, 0.01, 0.003))
        assertThat(sit.last().posture).isEqualTo(Posture.SEDENTARY)
        assertThat(sit.last().placement).isEqualTo(Placement.POCKET)
        assertThat(sit.last().featureNames).contains("incl_long")

        val stand = p.accept(frames(30, standing, 0.03, 0.02))
        assertThat(stand.last().posture).isEqualTo(Posture.STANDING)

        p.onContext(SensorChannel.PROXIMITY, t, "FAR")
        val desk = p.accept(frames(30, flat, 0.005, 0.0008))
        val off = desk.last()
        assertThat(off.placement).isEqualTo(Placement.OFF_BODY)
        assertThat(off.activityClass).isEqualTo(ActivityClass.OFF_BODY)
        assertThat(off.posture).isEqualTo(Posture.UNKNOWN)
        val firstOff = desk.first { it.placement == Placement.OFF_BODY }
        assertThat(firstOff.at).isLessThan(firstOff.start)

        p.onContext(SensorChannel.SCREEN, t, "UNLOCKED")
        val used = p.accept(frames(5, flat, 0.005, 0.0008))
        assertThat(used.last().activityClass).isEqualTo(ActivityClass.PRESUMED_SITTING)
        assertThat(used.last().posture).isEqualTo(Posture.SEDENTARY)

        p.onContext(SensorChannel.SCREEN, t, "OFF")
        val later = p.accept(frames(70, flat, 0.005, 0.0008))
        assertThat(later.last().activityClass).isEqualTo(ActivityClass.OFF_BODY)

        p.onContext(SensorChannel.PROXIMITY, t, "NEAR")
        p.onContext(SensorChannel.PROXIMITY, t, "FAR")
        assertThat(p.accept(frames(3, flat, 0.005, 0.0008)).last().placement).isEqualTo(Placement.OFF_BODY)
        p.accept(frames(3, unit(0.3, 0.6, 0.7), 2.0, 1.5))
        p.onContext(SensorChannel.PROXIMITY, t, "NEAR")
        val back = p.accept(frames(20, sitting, 0.01, 0.003))
        assertThat(back.last().placement).isEqualTo(Placement.POCKET)
        assertThat(back.last().posture).isEqualTo(Posture.SEDENTARY)
    }

    @Test
    fun `a put-down after sitting is presumed sitting at once, and starting media restarts the cap`() {
        val p = pipeline()
        p.onContext(SensorChannel.PROXIMITY, t, "NEAR")
        p.accept(frames(30, sitting, 0.01, 0.003))
        p.onContext(SensorChannel.PROXIMITY, t, "FAR")
        val desk = p.accept(frames(50, flat, 0.005, 0.0008))
        assertThat(desk.last().activityClass).isEqualTo(ActivityClass.PRESUMED_SITTING)
        p.onContext(SensorChannel.MEDIA, t, "PLAYING")
        val video = p.accept(frames(40, flat, 0.005, 0.0008))
        assertThat(video.last().activityClass).isEqualTo(ActivityClass.PRESUMED_SITTING)
    }

    @Test
    fun `a near reading between two windows keeps the phone in the pocket`() {
        val p = pipeline()
        p.onContext(SensorChannel.PROXIMITY, t, "NEAR")
        p.accept(frames(20, sitting, 0.01, 0.003))
        repeat(10) {
            p.onContext(SensorChannel.PROXIMITY, t, "FAR")
            p.accept(frames(1, sitting, 0.01, 0.003))
            p.onContext(SensorChannel.PROXIMITY, t, "NEAR")
            val r = p.accept(frames(1, sitting, 0.01, 0.003))
            r.lastOrNull()?.let { assertThat(it.placement).isEqualTo(Placement.POCKET) }
        }
    }

    @Test
    fun `the calibration protocol's windows give a personal threshold`() {
        val p = pipeline()
        p.onContext(SensorChannel.PROXIMITY, t, "NEAR")
        val windows = mutableListOf<WindowResult>()
        val segments = mutableListOf<ProtocolSegment>()
        fun step(index: Int, id: String, seconds: Int, g: DoubleArray, walk: Boolean) {
            windows += p.accept(frames(5, g, 0.05, 0.05))
            val start = t
            windows += p.accept(frames(seconds, g, if (walk) 0.4 else 0.02, if (walk) 0.1 else 0.01, walk))
            segments += ProtocolSegment(index + 1, index, id, null, PhoneLocation.POCKET, seconds, start, t, SegmentStatus.COMPLETED)
        }
        CalibrationProtocol.protocol.steps.forEachIndexed { i, s ->
            step(i, s.id, s.seconds, when (s.id) { "stand" -> standing; "sit" -> sitting; else -> standing }, s.id == "walk")
        }
        val result = CalibrationProtocol.evaluate(segments, windows, at = t, modelId = "activity_v2")
        assertThat(result).isInstanceOf(CalibrationResult.Ok::class.java)
        val c = (result as CalibrationResult.Ok).calibration
        assertThat(c.sitThreshold).isWithin(0.03).of((0.97 / sqrt(0.10 * 0.10 + 0.97 * 0.97 + 0.04) + 0.25 / sqrt(0.01 + 0.0625 + 0.9025)) / 2)
        assertThat(c.walkingShare).isAtLeast(0.6)

        val failed = CalibrationProtocol.evaluate(segments.filter { it.stepId != "walk" }, windows, at = t, modelId = "activity_v2")
        assertThat(failed).isEqualTo(CalibrationResult.Failed(CalibrationFailure.TOO_FEW_WINDOWS))
    }
}
