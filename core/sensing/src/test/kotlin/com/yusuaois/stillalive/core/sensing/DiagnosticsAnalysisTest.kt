package com.yusuaois.stillalive.core.sensing

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.StateSegment
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.sensing.diagnostics.HeartbeatSample
import com.yusuaois.stillalive.core.sensing.diagnostics.LongRunAnalysis
import com.yusuaois.stillalive.core.sensing.diagnostics.SamplingAnalysis
import com.yusuaois.stillalive.core.sensing.diagnostics.StepCounterEvent
import com.yusuaois.stillalive.core.sensing.diagnostics.StepLatencyAnalysis
import org.junit.Test

class DiagnosticsAnalysisTest {

    private val ms = 1_000_000L
    private val s = 1_000_000_000L

    @Test
    fun `sampling stats report rate, jitter, gaps and non-increasing timestamps`() {
        val t = (0 until 101).map { it * 20 * ms }.toMutableList()
        t.removeAt(50)
        t.add(60, t[59])
        val events = t.toLongArray()
        val arrival = LongArray(events.size) { events[it] + 150 * ms }
        val stats = SamplingAnalysis.analyze(events, arrival)!!
        assertThat(stats.samples).isEqualTo(101)
        assertThat(stats.intervalP50Ms).isEqualTo(20.0)
        assertThat(stats.intervalMaxMs).isEqualTo(40.0)
        assertThat(stats.nonIncreasing).isEqualTo(1)
        assertThat(stats.monotonic).isFalse()
        assertThat(stats.gaps).isEqualTo(0)
        assertThat(stats.deliveryDelayP50Ms).isEqualTo(150.0)
        assertThat(stats.meanRateHz).isWithin(0.01).of(50.0)
        assertThat(SamplingAnalysis.analyze(longArrayOf(1))).isNull()
    }

    @Test
    fun `step latency compares the counter as the app sees it with the step detector`() {
        val steps = LongArray(30) { 5 * s + it * 500 * ms }
        val counter = mutableListOf(StepCounterEvent(eventNanos = 0, arrivalNanos = 200 * ms, value = 1_000))
        var counted = 0
        for (k in 1..4) {
            val eventTime = 5 * s + k * 5 * s
            counted = steps.count { it <= eventTime }
            counter += StepCounterEvent(eventTime, eventTime + 1 * s, 1_000L + counted)
        }
        val stats = StepLatencyAnalysis.analyze(0, 90 * s, steps, counter, windowS = 60, threshold = 20)
        assertThat(stats.detectorSteps).isEqualTo(30)
        assertThat(stats.counterSteps).isEqualTo(30)
        assertThat(stats.baselineAtStart).isTrue()
        assertThat(stats.updateIntervalP50S).isEqualTo(5.0)
        assertThat(stats.deliveryDelayP50Ms).isEqualTo(1000.0)
        assertThat(stats.firstStepToFirstUpdateS).isEqualTo(6.0)
        val rule = stats.walkingRule!!
        assertThat(rule.truthOnsetS).isEqualTo(14.5)
        assertThat(rule.appOnsetS).isEqualTo(16.0)
        assertThat(rule.onsetDelayS).isEqualTo(1.5)
        assertThat(rule.truthOffsetS).isEqualTo(70.0)
        assertThat(rule.appOffsetS).isEqualTo(70.0)
        assertThat(rule.offsetDelayS).isEqualTo(0.0)
    }

    @Test
    fun `step latency without a step detector still reports the counter`() {
        val counter = listOf(StepCounterEvent(0, 100 * ms, 5), StepCounterEvent(10 * s, 12 * s, 25))
        val stats = StepLatencyAnalysis.analyze(0, 60 * s, null, counter)
        assertThat(stats.detectorSteps).isNull()
        assertThat(stats.counterSteps).isEqualTo(20)
        assertThat(stats.firstStepToFirstUpdateS).isNull()
        assertThat(stats.walkingRule!!.appOnsetS).isEqualTo(12.0)
        assertThat(stats.walkingRule!!.truthOnsetS).isNull()
    }

    @Test
    fun `long run counts sensing interruptions, suspended time, restarts and battery drain`() {
        val start = 1_800_000_000_000L
        val min = 60_000L
        val status = StateId("core.sensing.status")
        val sensing = listOf(
            StateSegment(status, "RUNNING", start - 5 * min, start + 30 * min),
            StateSegment(status, "RUNNING", start + 30 * min + 20_000, start + 60 * min),
            StateSegment(status, "RUNNING", start + 65 * min, null),
        )
        val screen = listOf(StateSegment(StateId("core.device.screen"), "OFF", start + 1 * min, null))
        val samples = buildList {
            add(HeartbeatSample(start, start, 0, 0, 80.0, 4_000_000, processStart = true, wakeLock = true))
            for (k in 1..60) add(HeartbeatSample(start + k * min, start + k * min + 500, k * min, (k * min * 0.7).toLong(), 80.0 - k * 0.05, 4_000_000L - k * 2_000, wakeLock = true))
            add(HeartbeatSample(start + 65 * min, start + 65 * min, 65 * min, 10, 76.5, 3_870_000, processStart = true, wakeLock = true))
            for (k in 66..120) add(HeartbeatSample(start + k * min, start + k * min + 30_000, k * min, 10 + (k - 65) * min, 76.5 - (k - 65) * 0.05, 3_870_000L - (k - 65) * 2_000, wakeLock = true))
        }
        val summary = LongRunAnalysis.analyze(start, start + 120 * min, sensing, screen, samples)
        assertThat(summary.durationH).isEqualTo(2.0)
        assertThat(summary.interruptionCount).isEqualTo(2)
        assertThat(summary.interruptions.map { it.durationS }).containsExactly(20.0, 300.0).inOrder()
        assertThat(summary.longestInterruptionS).isEqualTo(300.0)
        assertThat(summary.sensingCoverage).isWithin(1e-4).of(1 - 320.0 / 7200)
        assertThat(summary.screenOffShare).isWithin(1e-4).of(119.0 / 120)
        assertThat(summary.processStarts).isEqualTo(2)
        assertThat(summary.lateHeartbeats).isEqualTo(55)
        assertThat(summary.maxHeartbeatDelayS).isEqualTo(30.0)
        assertThat(summary.deepSleepShare).isWithin(1e-3).of(18.0 / 115)
        assertThat(summary.batteryPercentPerHour).isWithin(1e-2).of((80.0 - (76.5 - 55 * 0.05)) / 2)
        assertThat(summary.mahPerHour).isNotNull()
        assertThat(summary.wakeLock).isTrue()
        assertThat(summary.pluggedDuringTest).isFalse()
    }
}
