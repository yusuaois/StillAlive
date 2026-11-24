package com.yusuaois.stillalive.core.sensing

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.sensing.replay.ScenarioComposer
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class ScenarioComposerTest {

    private val composer = ScenarioComposer(TestAssets.library)

    @Test
    fun `the replay library matches the committed index`() {
        val lib = TestAssets.library
        assertThat(lib.index.frames).isEqualTo(205_056)
        assertThat(lib.index.segments).hasSize(257)
        assertThat(lib.subjects).containsExactly(2, 4, 9, 10, 12, 13, 18, 20, 24).inOrder()
    }

    @Test
    fun `office day has exactly ten hours of frames and the scripted ground truth`() {
        val office = composer.compose(TestAssets.scenario("office_day"))
        assertThat(office.totalFrames).isEqualTo(600 * 60 * 50)
        assertThat(office.truth.map { it.activity }).containsExactlyElementsIn(TestAssets.scenario("office_day").steps.map { it.activity }).inOrder()
        val fourthStep = office.truth[3]
        assertThat(fourthStep.activity).isEqualTo(ActivityClass.SITTING)
        assertThat(fourthStep.startFrame).isEqualTo(17 * 60 * 50)
        assertThat(office.truthAt(fourthStep.startFrame + 10)).isEqualTo(ActivityClass.SITTING)
        assertThat(office.truthAt(fourthStep.startFrame - 1)).isEqualTo(ActivityClass.WALKING_UPSTAIRS)
        val shortStand = office.truth.single { it.activity == ActivityClass.STANDING && it.endFrame - it.startFrame == (0.5 * 60 * 50).roundToInt() }
        assertThat(shortStand.endFrame - shortStand.startFrame).isEqualTo(1_500)
    }

    @Test
    fun `cross-fades keep joins within the range of natural motion`() {
        val mix = composer.compose(TestAssets.scenario("office_day"))
        val frames = mix.read(0, mix.totalFrames, t0 = 0)
        fun jump(f: Int) = (0..2).sumOf { abs(frames.acc[f * 3 + it] - frames.acc[(f - 1) * 3 + it]).toDouble() }
        val joinFrames = mix.pieces.drop(1).flatMap { it.outStart until it.outStart + 25 }.toSet()
        val joinMax = joinFrames.maxOf(::jump)
        val naturalMax = (1 until mix.totalFrames).filter { it !in joinFrames }.maxOf(::jump)
        assertThat(joinMax).isAtMost(naturalMax + 1.0)

        val hard = ScenarioComposer(TestAssets.library, crossfadeFrames = 0).compose(TestAssets.scenario("office_day"))
        val hardFrames = hard.read(0, hard.totalFrames, t0 = 0)
        val staticJoins = hard.pieces.drop(1).filter { it.segment.activity == ActivityClass.SITTING }.map { it.outStart }
        val hardSteps = staticJoins.map { f -> (0..2).sumOf { abs(hardFrames.acc[f * 3 + it] - hardFrames.acc[(f - 1) * 3 + it]).toDouble() } }
        val fadedSteps = mix.pieces.drop(1).filter { it.segment.activity == ActivityClass.SITTING }
            .map { p -> (p.outStart until p.outStart + 25).maxOf(::jump) }
        assertThat(fadedSteps.average()).isLessThan(hardSteps.average())
    }

    @Test
    fun `composition is deterministic`() {
        val a = composer.compose(TestAssets.scenario("short_mix"))
        val b = composer.compose(TestAssets.scenario("short_mix"))
        assertThat(a.pieces).isEqualTo(b.pieces)
        assertThat(a.read(1_000, 500, 0).acc).isEqualTo(b.read(1_000, 500, 0).acc)
    }
}
