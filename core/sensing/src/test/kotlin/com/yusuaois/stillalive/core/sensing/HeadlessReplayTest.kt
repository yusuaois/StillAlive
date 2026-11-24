package com.yusuaois.stillalive.core.sensing

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.ml.smoothing.PostureMapper
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.data.MotionFrames
import com.yusuaois.stillalive.core.sensing.pipeline.PostureTracker
import com.yusuaois.stillalive.core.sensing.pipeline.ClassifierPipeline
import com.yusuaois.stillalive.core.sensing.pipeline.TrackerChange
import com.yusuaois.stillalive.core.sensing.replay.ScenarioComposer
import org.junit.Test

/**
 * Scenarios replayed headless through the real pipeline (frames → features → model → smoother); posture agreement
 * with the ground truth must be ≥ 90 %, excluding the first 5 s after each true transition.
 */
class HeadlessReplayTest {

    private data class Agreement(val windows: Int, val agree: Int, val sedentaryWindows: Int, val sedentaryAgree: Int, val changes: Int) {
        val rate: Double get() = agree.toDouble() / windows
        val sedentaryRate: Double get() = sedentaryAgree.toDouble() / sedentaryWindows
    }

    private fun replay(id: String): Agreement {
        val composed = ScenarioComposer(TestAssets.library).compose(TestAssets.scenario(id))
        val pipeline = ClassifierPipeline(TestAssets.fullClassifier, TestAssets.accOnlyClassifier)
        val tracker = PostureTracker()
        val transitions = composed.truth.drop(1).map { it.startFrame }
        var windows = 0
        var agree = 0
        var sedWindows = 0
        var sedAgree = 0
        var changes = 0
        var frame = 0
        while (frame < composed.totalFrames) {
            val count = minOf(3_000, composed.totalFrames - frame)
            for (result in pipeline.accept(composed.read(frame, count, frame * MotionFrames.PERIOD_MS))) {
                changes += tracker.update(result).count { it is TrackerChange.PostureChanged }
                val centre = ((result.start + result.end) / 2 / MotionFrames.PERIOD_MS).toInt()
                val settling = transitions.any { centre - it in 0 until 5 * 50 }
                if (settling) continue
                val truth = PostureMapper.map(composed.truthAt(centre))
                windows++
                if (result.posture == truth) agree++
                if (truth == Posture.SEDENTARY) {
                    sedWindows++
                    if (result.posture == truth) sedAgree++
                }
            }
            frame += count
        }
        return Agreement(windows, agree, sedWindows, sedAgree, changes).also {
            println("$id: ${it.windows} windows, posture agreement ${"%.1f".format(100 * it.rate)} %, " +
                "sedentary recall ${"%.1f".format(100 * it.sedentaryRate)} %, ${it.changes} posture changes " +
                "(${composed.truth.size} scripted steps)")
        }
    }

    @Test
    fun `short mix reaches at least 90 percent posture agreement`() {
        assertThat(replay("short_mix").rate).isAtLeast(0.90)
    }

    @Test
    fun `office day reaches at least 90 percent posture agreement`() {
        val office = replay("office_day")
        assertThat(office.rate).isAtLeast(0.90)
        assertThat(office.sedentaryRate).isAtLeast(0.90)
    }
}
