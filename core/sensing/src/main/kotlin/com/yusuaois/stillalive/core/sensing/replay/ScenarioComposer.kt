package com.yusuaois.stillalive.core.sensing.replay

import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.data.MotionFrames
import kotlin.math.roundToInt
import kotlin.random.Random

/** One piece of a composed scenario: [length] frames of [segment] from [segmentOffset], placed at output frame [outStart]. */
data class Piece(val segment: ReplaySegment, val segmentOffset: Int, val length: Int, val outStart: Int) {
    val outEnd: Int get() = outStart + length
}

/** Ground truth: frames [startFrame, endFrame) belong to [activity]. */
data class TruthSpan(val startFrame: Int, val endFrame: Int, val activity: ActivityClass)

/**
 * Builds a long scenario from short UCI segments: each step cycles through one subject's segments of that activity in
 * seeded order, with consecutive pieces cross-faded linearly over [crossfadeFrames] (0.5 s). Frames are generated lazily.
 */
class ScenarioComposer(private val library: ReplayLibrary, private val crossfadeFrames: Int = 25) {

    fun compose(scenario: Scenario): ComposedScenario {
        val subjects = scenario.subjects.ifEmpty { library.subjects }
        val pieces = mutableListOf<Piece>()
        val truth = mutableListOf<TruthSpan>()
        var outPos = 0
        var stepStart = 0
        scenario.steps.forEachIndexed { stepIndex, step ->
            val required = (step.minutes * 60 * MotionFrames.SAMPLE_RATE_HZ).roundToInt()
            val subject = subjects[stepIndex % subjects.size]
            val candidates = library.segments(subject, step.activity)
            require(candidates.isNotEmpty()) { "Subject $subject has no ${step.activity} segments" }
            val order = candidates.shuffled(Random(scenario.seed * 1_000 + stepIndex))
            var produced = 0
            var next = 0
            while (produced < required) {
                val segment = order[next++ % order.size]
                val first = pieces.isEmpty()
                val length = if (first) minOf(segment.length, required - produced)
                else minOf(segment.length, required - produced + crossfadeFrames)
                val start = if (first) 0 else outPos - crossfadeFrames
                pieces += Piece(segment, 0, length, start)
                outPos = start + length
                produced += if (first) length else length - crossfadeFrames
            }
            truth += TruthSpan(stepStart, stepStart + required, step.activity)
            stepStart += required
        }
        check(outPos == stepStart) { "composition bookkeeping is inconsistent" }
        return ComposedScenario(scenario, library, pieces, truth, crossfadeFrames)
    }
}

/** A composed scenario: its pieces and ground truth; [read] generates frames on demand. Not thread-safe. */
class ComposedScenario internal constructor(
    val scenario: Scenario,
    private val library: ReplayLibrary,
    val pieces: List<Piece>,
    val truth: List<TruthSpan>,
    private val crossfade: Int,
) {
    val totalFrames: Int = truth.last().endFrame

    private val starts = IntArray(pieces.size) { pieces[it].outStart }
    private val a = FloatArray(3)
    private val g = FloatArray(3)
    private val pa = FloatArray(3)
    private val pg = FloatArray(3)

    fun truthAt(frame: Int): ActivityClass {
        var lo = 0
        var hi = truth.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (truth[mid].startFrame <= frame) lo = mid else hi = mid - 1
        }
        return truth[lo].activity
    }

    /** Frames [fromFrame, fromFrame + count) with timestamps starting at [t0]. */
    fun read(fromFrame: Int, count: Int, t0: Long): MotionFrames {
        require(fromFrame >= 0 && count >= 0 && fromFrame + count <= totalFrames)
        val acc = FloatArray(count * 3)
        val gyro = FloatArray(count * 3)
        for (i in 0 until count) {
            val f = fromFrame + i
            val p = pieceIndexAt(f)
            val piece = pieces[p]
            library.read(piece.segment.offset + piece.segmentOffset + (f - piece.outStart), a, 0, g, 0)
            val intoPiece = f - piece.outStart
            if (p > 0 && intoPiece < crossfade) {
                val prev = pieces[p - 1]
                library.read(prev.segment.offset + prev.segmentOffset + (f - prev.outStart), pa, 0, pg, 0)
                val w = (intoPiece + 1).toFloat() / (crossfade + 1)
                for (axis in 0..2) {
                    a[axis] = pa[axis] * (1 - w) + a[axis] * w
                    g[axis] = pg[axis] * (1 - w) + g[axis] * w
                }
            }
            System.arraycopy(a, 0, acc, i * 3, 3)
            System.arraycopy(g, 0, gyro, i * 3, 3)
        }
        return MotionFrames(t0, count, acc, gyro)
    }

    /** Index of the last piece that starts at or before [frame]. */
    private fun pieceIndexAt(frame: Int): Int {
        var lo = 0
        var hi = starts.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (starts[mid] <= frame) lo = mid else hi = mid - 1
        }
        return lo
    }
}
