package com.yusuaois.stillalive.core.ml

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.ml.smoothing.PostureMapper
import com.yusuaois.stillalive.core.ml.smoothing.PostureSmoother
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture
import org.junit.Test

/** Mirrors ml/tests/test_smoothing.py (the Python reference of the smoother). */
class PostureSmootherTest {

    private val classes = ActivityClass.MODEL_V1
    private val uniform = DoubleArray(classes.size) { 1.0 / classes.size }
    private val sit = classes.indexOf(ActivityClass.SITTING)
    private val stand = classes.indexOf(ActivityClass.STANDING)
    private val walk = classes.indexOf(ActivityClass.WALKING)

    private fun onehot(index: Int, confidence: Double = 0.9) =
        DoubleArray(classes.size) { if (it == index) confidence else (1 - confidence) / (classes.size - 1) }

    private fun run(sequence: List<DoubleArray>, priors: DoubleArray = uniform) =
        PostureSmoother(classes, priors).let { s -> sequence.map(s::update) }

    @Test
    fun `a single window flicker is suppressed`() {
        val out = run(List(5) { onehot(sit) } + listOf(onehot(stand)) + List(5) { onehot(sit) })
        assertThat(out.map { it.activityClass }.toSet()).containsExactly(ActivityClass.SITTING)
        assertThat(out.map { it.posture }).doesNotContain(Posture.STANDING)
        assertThat(out.count { it.posture == Posture.UNKNOWN }).isAtMost(1)
    }

    @Test
    fun `a lasting change switches after the hold period`() {
        val out = run(List(5) { onehot(sit) } + List(6) { onehot(walk, 0.95) })
        assertThat(out.take(5).map { it.activityClass }).containsExactlyElementsIn(List(5) { ActivityClass.SITTING })
        val firstWalk = out.indexOfFirst { it.activityClass == ActivityClass.WALKING }
        assertThat(firstWalk).isIn(6..8)
        assertThat(out.drop(firstWalk).map { it.posture }.toSet()).containsExactly(Posture.ACTIVE)
    }

    @Test
    fun `ambiguous evidence yields an unknown posture`() {
        val out = run(List(4) { uniform })
        assertThat(out.map { it.posture }.toSet()).containsExactly(Posture.UNKNOWN)
        assertThat(out.all { it.confidence < 0.5 }).isTrue()
    }

    @Test
    fun `priors scale the evidence`() {
        val priors = uniform.copyOf().also { it[stand] = 0.5 }
        val sum = priors.sum()
        for (i in priors.indices) priors[i] /= sum
        val p = DoubleArray(classes.size) { 0.1 }.also { it[sit] = 0.3; it[stand] = 0.3 }
        val total = p.sum()
        for (i in p.indices) p[i] /= total
        assertThat(run(List(3) { p }, priors).last().activityClass).isEqualTo(ActivityClass.SITTING)
    }

    @Test
    fun `classes map to postures as in the data contract`() {
        assertThat(PostureMapper.map(ActivityClass.LYING)).isEqualTo(Posture.SEDENTARY)
        assertThat(PostureMapper.map(ActivityClass.WALKING_DOWNSTAIRS)).isEqualTo(Posture.ACTIVE)
        assertThat(PostureMapper.map(ActivityClass.STANDING)).isEqualTo(Posture.STANDING)
        assertThat(PostureMapper.map(ActivityClass.OFF_BODY)).isEqualTo(Posture.UNKNOWN)
        assertThat(PostureMapper.map(ActivityClass.PRESUMED_SITTING)).isEqualTo(Posture.SEDENTARY)
    }
}
