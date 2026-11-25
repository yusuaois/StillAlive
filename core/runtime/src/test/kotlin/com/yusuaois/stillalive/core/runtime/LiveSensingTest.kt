package com.yusuaois.stillalive.core.runtime

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.data.MotionFrames
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.sensing.replay.Scenario
import com.yusuaois.stillalive.core.sensing.replay.ScenarioComposer
import com.yusuaois.stillalive.core.sensing.replay.ScenarioStep
import com.yusuaois.stillalive.core.sensing.source.SensorBatch
import com.yusuaois.stillalive.core.sensing.source.SensorChannel
import com.yusuaois.stillalive.core.sensing.source.SensorSource
import com.yusuaois.stillalive.core.sensing.source.TimeAnchor
import com.yusuaois.stillalive.core.testing.TestAssets
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class LiveSensingTest {

    private fun at(time: String) = TestRuntime.at("2026-11-21T$time")
    private val start = at("09:00")

    /** A live source that replays prepared batches and then stays open like a real sensor stream. */
    private class FakeSource(
        override val channels: Set<SensorChannel>,
        override val unavailable: Map<SensorChannel, String>,
        private val batches: List<SensorBatch>,
    ) : SensorSource {
        override val id = "fake"
        override fun start(): Flow<SensorBatch> = flow {
            batches.forEach { emit(it) }
            awaitCancellation()
        }
    }

    /** 2 min sitting + 1 min walking of UCI test subject 13, as frames on the 50 Hz grid starting at [t0]. */
    private fun frames(t0: Long): MotionFrames {
        val scenario = Scenario(
            id = "live_test", name = LocalizedText.verbatim("live test"), start = "09:00", subjects = listOf(13),
            steps = listOf(ScenarioStep(ActivityClass.SITTING, 2.0), ScenarioStep(ActivityClass.WALKING, 1.0)),
        )
        val composed = ScenarioComposer(TestAssets.replayCatalog.library()).compose(scenario)
        return composed.read(0, composed.totalFrames, t0)
    }

    /** Android-like raw batches: separate acc/gyro batches of 25 samples, timestamps jittered by up to ±4 ms. */
    private fun rawBatches(frames: MotionFrames, anchorEpochMs: Long): List<SensorBatch> {
        val anchor = TimeAnchor(anchorEpochMs, elapsedNanos = 0)
        val out = mutableListOf<SensorBatch>()
        var i = 0
        while (i < frames.count) {
            val n = minOf(25, frames.count - i)
            val t = LongArray(n) { k -> ((frames.timeOf(i + k) - anchorEpochMs) + ((i + k) * 37 % 9 - 4)) * 1_000_000 }
            out += SensorBatch.RawMotion(SensorChannel.ACC, t, frames.acc.copyOfRange(i * 3, (i + n) * 3), anchor)
            out += SensorBatch.RawMotion(SensorChannel.GYRO, t.copyOf(), frames.gyro!!.copyOfRange(i * 3, (i + n) * 3), anchor)
            i += n
        }
        return out
    }

    @Test
    fun `raw Android batches are resampled and classified, gaps close the sensing segment, steps are counted per minute`() = runTest {
        val rt = TestRuntime(this, liveStart = start)
        val session = rt.startLive()
        val block1 = frames(start)
        val block2Start = block1.end + 10_000
        val block2 = frames(block2Start)
        val batches = buildList {
            add(SensorBatch.DeviceState(SensorChannel.SCREEN, start, "ON"))
            add(SensorBatch.Steps(at("09:00:10"), 1_000))
            add(SensorBatch.Steps(at("09:00:40"), 1_010))
            addAll(rawBatches(block1, start))
            add(SensorBatch.Steps(at("09:01:05"), 1_030))
            add(SensorBatch.Steps(at("09:02:30"), 1_031))
            addAll(rawBatches(block2, start))
        }
        val tapped = mutableListOf<Pair<Int, Long?>>()
        session.sensing.frameTap = FrameTap { f, steps, screenOn ->
            check(screenOn)
            tapped += f.count to steps
        }
        val source = FakeSource(setOf(SensorChannel.ACC, SensorChannel.GYRO, SensorChannel.STEPS, SensorChannel.SCREEN), mapOf(SensorChannel.STEP_DETECTOR to "no_sensor"), batches)
        val job = session.attachSource(source)
        runCurrent()
        rt.liveClock.advanceTo(block2.end + 1_000)
        runCurrent()

        val degraded = rt.events("core.sensing.degraded").single().payload
        assertThat(degraded.getValue("channel").jsonPrimitive.content).isEqualTo("STEP_DETECTOR")
        assertThat(degraded.getValue("reason").jsonPrimitive.content).isEqualTo("no_sensor")
        assertThat(session.hub.state(CoreIds.SCREEN).value.value).isEqualTo("ON")

        assertThat(tapped.sumOf { it.first }).isAtLeast(block1.count + block2.count - 10)
        val postures = session.hub.segments(CoreIds.POSTURE, TimeRange.Today).map { it.value }
        assertThat(postures.indexOf("SEDENTARY")).isLessThan(postures.indexOf("ACTIVE"))
        assertThat(postures.lastIndexOf("SEDENTARY")).isGreaterThan(postures.indexOf("ACTIVE"))
        val status = session.hub.segments(CoreIds.SENSING_STATUS, TimeRange.Today)
        assertThat(status).hasSize(2)
        assertThat(status[0].end).isAtMost(block1.end)
        assertThat(status[0].end).isAtLeast(block1.end - 100)
        assertThat(status[1].end).isNull()

        job.cancel()
        runCurrent()
        assertThat(session.hub.state(CoreIds.SENSING_STATUS).value.value).isNull()
        val steps = session.hub.query(MetricQuery(CoreIds.STEPS, TimeRange.Today, bucket = com.yusuaois.stillalive.core.model.data.Bucket.MINUTE))
        val perMinute = steps.buckets.filter { (it.value ?: 0.0) > 0 }.associate { it.start to it.value }
        assertThat(perMinute).containsExactly(at("09:00"), 10.0, at("09:01"), 20.0, at("09:02"), 1.0)
        val software = session.hub.query(MetricQuery(CoreIds.STEPS_SOFTWARE, TimeRange.Today)).value!!
        assertThat(software).isIn(com.google.common.collect.Range.closed(150.0, 260.0))
        assertThat(tapped.last().second).isEqualTo(1_031L)
    }

    @Test
    fun `replaying frames on the grid needs no resampling`() = runTest {
        val rt = TestRuntime(this, liveStart = start)
        val session = rt.startLive()
        val block = frames(start)
        session.attachSource(FakeSource(setOf(SensorChannel.ACC, SensorChannel.GYRO), emptyMap(), listOf(SensorBatch.Frames(block))))
        runCurrent()
        rt.liveClock.advanceTo(block.end)
        runCurrent()
        assertThat(session.sensing.latest.value).isNotNull()
        assertThat(rt.events("core.sensing.degraded")).isEmpty()
        assertThat(session.hub.segments(CoreIds.ACTIVITY_CLASS, TimeRange.Today).map { it.value }).contains("SITTING")
    }

    @Test
    fun `clear today removes today's data and records it`() = runTest {
        val rt = TestRuntime(this, liveStart = start)
        val session = rt.startLive()
        session.recorder.record(start, ActivityClass.SITTING, com.yusuaois.stillalive.core.model.activity.Posture.SEDENTARY, 0.9f)
        rt.advanceTo(at("09:10"))
        session.recorder.record(at("09:10"), ActivityClass.WALKING, com.yusuaois.stillalive.core.model.activity.Posture.ACTIVE, 0.9f)
        rt.advanceTo(at("09:20"))
        session.clearToday()
        assertThat(session.hub.segments(CoreIds.POSTURE, TimeRange.Today).map { it.value }).containsExactly("ACTIVE")
        assertThat(rt.events("core.data.cleared")).hasSize(1)
        assertThat(rt.events("core.session.started")).isEmpty()
    }

    @Suppress("unused")
    private val date = LocalDate.of(2026, 11, 21)
}
