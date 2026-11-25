package com.yusuaois.stillalive.feature.activity

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ActivityTest {

    private val c = ActivityConfig()

    @Test
    fun `walking from 20 steps in the window`() {
        assertThat(ActivityRules.motion(19.0, c)).isEqualTo(Motion.STILL)
        assertThat(ActivityRules.motion(20.0, c)).isEqualTo(Motion.WALKING)
    }

    @Test
    fun `activity index boundaries 500 and 1500`() {
        assertThat(ActivityRules.intensity(0.0, c)).isEqualTo(Intensity.LOW)
        assertThat(ActivityRules.intensity(499.0, c)).isEqualTo(Intensity.LOW)
        assertThat(ActivityRules.intensity(500.0, c)).isEqualTo(Intensity.MEDIUM)
        assertThat(ActivityRules.intensity(1_499.0, c)).isEqualTo(Intensity.MEDIUM)
        assertThat(ActivityRules.intensity(1_500.0, c)).isEqualTo(Intensity.HIGH)
        val odd = c.copy(mediumSteps = 800, highSteps = 600)
        assertThat(ActivityRules.intensity(800.0, odd)).isEqualTo(Intensity.MEDIUM)
        assertThat(ActivityRules.intensity(801.0, odd)).isEqualTo(Intensity.HIGH)
    }

    private fun at(time: String) = TestRuntime.at("2026-11-23T$time")

    private suspend fun TestScope.runtime(start: String): TestRuntime {
        val rt = TestRuntime(this, plugins = listOf(ActivityPluginFactory))
        rt.startSynthetic(at(start))
        rt.session.hub.setState(ActivityIds.SENSING, "RUNNING", at(start))
        rt.advanceBy(1.seconds)
        return rt
    }

    /** Pushes steps like the core: one 5 s bucket at a time, after the bucket is over. */
    private suspend fun TestRuntime.walk(minutes: Int, stepsPer5s: Int) {
        repeat(minutes * 12) {
            val bucket = clock.now()
            advanceBy(5.seconds)
            session.hub.pushPoint(MetricPoint(ActivityIds.STEPS, bucket, stepsPer5s.toDouble()))
            scope.testScheduler.runCurrent()
        }
    }

    private fun TestRuntime.motion() = session.hub.state(ActivityIds.MOTION).value.value
    private fun TestRuntime.intensity() = session.hub.state(ActivityIds.INTENSITY).value.value

    @Test
    fun `walking starts with the steps and ends when the last minute holds fewer than 20`() = runTest {
        val rt = runtime("09:00")
        assertThat(rt.motion()).isEqualTo("STILL")
        assertThat(rt.intensity()).isEqualTo("LOW")
        rt.walk(minutes = 2, stepsPer5s = 9)
        assertThat(rt.motion()).isEqualTo("WALKING")
        val stopped = rt.clock.now()
        rt.advanceBy(40.seconds)
        assertThat(rt.motion()).isEqualTo("WALKING")
        rt.advanceBy(10.seconds)
        assertThat(rt.motion()).isEqualTo("STILL")
        val segments = rt.session.hub.segments(ActivityIds.MOTION, TimeRange.Today).filter { it.value == "WALKING" }
        assertThat(segments).hasSize(1)
        assertThat(segments.single().end!!).isIn(com.google.common.collect.Range.closed(stopped + 45_000, stopped + 47_000))
        val walking = rt.session.hub.query(MetricQuery(ActivityIds.WALKING_TIME, TimeRange.Today)).value!!
        assertThat(walking).isAtLeast(2.minutes.inWholeMilliseconds.toDouble())
    }

    @Test
    fun `the activity index climbs with 30-minute steps and falls back to low`() = runTest {
        val rt = runtime("09:00")
        rt.walk(minutes = 5, stepsPer5s = 10)
        assertThat(rt.intensity()).isEqualTo("MEDIUM")
        rt.walk(minutes = 8, stepsPer5s = 10)
        assertThat(rt.intensity()).isEqualTo("HIGH")
        val last = rt.session.hub.query(MetricQuery(ActivityIds.RECENT_STEPS, TimeRange.Today, agg = Aggregation.LAST)).value!!
        assertThat(last).isAtLeast(1_500.0)
        rt.advanceBy(31.minutes)
        assertThat(rt.intensity()).isEqualTo("LOW")
        assertThat(rt.session.hub.query(MetricQuery(ActivityIds.RECENT_STEPS, TimeRange.Today, agg = Aggregation.LAST)).value).isEqualTo(0.0)
        assertThat(rt.session.hub.segments(ActivityIds.INTENSITY, TimeRange.Today).map { it.value }).containsExactly("LOW", "MEDIUM", "HIGH", "MEDIUM", "LOW").inOrder()
    }

    @Test
    fun `no walking state while sensing is off`() = runTest {
        val rt = runtime("09:00")
        rt.session.hub.setState(ActivityIds.SENSING, null, rt.clock.now())
        rt.advanceBy(1.seconds)
        assertThat(rt.motion()).isNull()
        assertThat(rt.clock.nextWakeup()).isNull()
    }
}
