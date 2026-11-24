package com.yusuaois.stillalive.core.sensing.recording

import com.yusuaois.stillalive.core.model.activity.ActivityClass
import kotlinx.serialization.Serializable

/**
 * How a protocol segment (one attempt at a step) ended. SKIPPED and ABORTED (redo) data are not used for training;
 * STOPPED keeps the data recorded so far.
 */
enum class SegmentStatus {
    COMPLETED,
    SKIPPED,
    ABORTED,
    STOPPED,
}

/**
 * One attempt at a protocol step, written to the sidecar. Times are epoch ms; [status] is null while the segment
 * runs and [pausedMs] is unlabelled paused time inside [start, end).
 */
@Serializable
data class ProtocolSegment(
    val segment: Int,
    val stepIndex: Int,
    val stepId: String,
    val activity: ActivityClass?,
    val location: PhoneLocation,
    val plannedSeconds: Int,
    val start: Long,
    val end: Long? = null,
    val status: SegmentStatus? = null,
    val pausedMs: Long = 0,
    val countSteps: Int? = null,
    val conditions: Map<String, String> = emptyMap(),
)

/** Phase of a step: an unlabelled PREPARE lead-in, then RUN, during which the labels are written. */
enum class ProtocolPhase {
    PREPARE,
    RUN,
}

/** What the person should hear and feel; the Android side turns cues into vibration and speech. */
sealed interface ProtocolCue {
    /** Lead-in of [step]: "Next: … — starting in [seconds] s". */
    data class Prepare(val stepIndex: Int, val step: ProtocolStep, val seconds: Int) : ProtocolCue

    /** [step] starts now. */
    data class Start(val stepIndex: Int, val step: ProtocolStep) : ProtocolCue

    /** [step] follows in [inSeconds] seconds. */
    data class Upcoming(val stepIndex: Int, val step: ProtocolStep, val inSeconds: Int) : ProtocolCue

    data object Paused : ProtocolCue
    data object Resumed : ProtocolCue

    /** The protocol ended: [completed] = the last step ran out, false = stopped by the user. */
    data class Finished(val completed: Boolean) : ProtocolCue
}

/** The runner as shown on screen. [phaseEnd] is null while paused; then [remainingMs] holds the frozen countdown. */
data class ProtocolProgress(
    val stepIndex: Int,
    val phase: ProtocolPhase,
    val phaseEnd: Long?,
    val remainingMs: Long,
    val paused: Boolean,
    val finished: Boolean,
    val segments: List<ProtocolSegment>,
)

/**
 * Guided recording: walks through a [RecordingProtocol] and writes labels into [labels] at `now` when a cue is given.
 * Pure and deterministic: the caller passes the clock time and runs [advance] at [nextDeadline]. Every step attempt
 * is a numbered segment recording pause, skip and redo.
 */
class ProtocolRunner(val protocol: RecordingProtocol, private val labels: LabelTimeline) {
    private var stepIndex = 0
    private var phase = ProtocolPhase.PREPARE
    private var phaseEnd = 0L
    private var pausedAt: Long? = null
    private var upcomingDone = false
    private var started = false
    private var segmentSeq = 0
    private val segments = ArrayList<ProtocolSegment>()

    var finished: Boolean = false
        private set

    val steps: List<ProtocolStep> get() = protocol.steps

    fun start(now: Long): List<ProtocolCue> {
        check(!started) { "already started" }
        started = true
        return enterStep(0, now)
    }

    /** Applies every deadline at or before [now]: upcoming announcements, phase ends, step changes. */
    fun advance(now: Long): List<ProtocolCue> {
        val cues = ArrayList<ProtocolCue>()
        while (started && !finished && pausedAt == null) {
            val upcoming = upcomingAt()
            if (upcoming != null && upcoming <= now && upcoming < phaseEnd) {
                upcomingDone = true
                val next = stepIndex + 1
                cues += ProtocolCue.Upcoming(next, steps[next], ((phaseEnd - upcoming) / 1000).toInt())
                continue
            }
            if (phaseEnd > now) break
            cues += when (phase) {
                ProtocolPhase.PREPARE -> enterRun(now)
                ProtocolPhase.RUN -> {
                    closeSegment(now, SegmentStatus.COMPLETED)
                    enterStep(stepIndex + 1, now)
                }
            }
        }
        return cues
    }

    /** The next moment [advance] has something to do; null while paused or finished. */
    fun nextDeadline(): Long? {
        if (!started || finished || pausedAt != null) return null
        return listOfNotNull(upcomingAt()?.takeIf { it < phaseEnd }, phaseEnd).min()
    }

    fun pause(now: Long): List<ProtocolCue> {
        if (!started || finished || pausedAt != null) return emptyList()
        pausedAt = now
        labels.set(now, RecordingLabels.NONE)
        return listOf(ProtocolCue.Paused)
    }

    fun resume(now: Long): List<ProtocolCue> {
        val since = pausedAt ?: return emptyList()
        pausedAt = null
        val paused = now - since
        phaseEnd += paused
        if (phase == ProtocolPhase.RUN) {
            val current = segments.last()
            segments[segments.lastIndex] = current.copy(pausedMs = current.pausedMs + paused)
            labels.set(now, runLabels(steps[stepIndex], current.segment))
        }
        return listOf(ProtocolCue.Resumed)
    }

    /** Ends the current step early (its data are not used) and goes on with the next one. */
    fun skip(now: Long): List<ProtocolCue> {
        if (!started || finished) return emptyList()
        pausedAt?.let { resume(now) }
        if (phase == ProtocolPhase.RUN) {
            closeSegment(now, SegmentStatus.SKIPPED)
        } else {
            val step = steps[stepIndex]
            segments += ProtocolSegment(
                ++segmentSeq, stepIndex, step.id, step.activity, step.location, step.seconds, now, now, SegmentStatus.SKIPPED,
                countSteps = step.countSteps, conditions = step.conditions,
            )
        }
        return enterStep(stepIndex + 1, now)
    }

    /** Discards the current attempt and starts the same step again (with its lead-in). */
    fun redo(now: Long): List<ProtocolCue> {
        if (!started || finished) return emptyList()
        pausedAt?.let { resume(now) }
        if (phase == ProtocolPhase.RUN) closeSegment(now, SegmentStatus.ABORTED)
        return enterStep(stepIndex, now)
    }

    /** Ends the protocol; a running segment keeps its data (status STOPPED). */
    fun stop(now: Long): List<ProtocolCue> {
        if (!started || finished) return emptyList()
        if (phase == ProtocolPhase.RUN) {
            pausedAt?.let { since -> segments[segments.lastIndex] = segments.last().let { it.copy(pausedMs = it.pausedMs + (now - since)) } }
            closeSegment(now, SegmentStatus.STOPPED)
        }
        pausedAt = null
        return finish(now, completed = false)
    }

    fun progress(now: Long): ProtocolProgress {
        val paused = pausedAt
        return ProtocolProgress(
            stepIndex = stepIndex.coerceAtMost(steps.lastIndex),
            phase = phase,
            phaseEnd = if (paused != null || finished) null else phaseEnd,
            remainingMs = if (finished) 0 else (phaseEnd - (paused ?: now)).coerceAtLeast(0),
            paused = paused != null,
            finished = finished,
            segments = segments.toList(),
        )
    }

    fun segments(): List<ProtocolSegment> = segments.toList()

    private fun enterStep(index: Int, now: Long): List<ProtocolCue> {
        if (index > steps.lastIndex) return finish(now, completed = true)
        stepIndex = index
        upcomingDone = false
        val step = steps[index]
        if (step.prepareSeconds > 0) {
            phase = ProtocolPhase.PREPARE
            phaseEnd = now + step.prepareSeconds * 1000L
            labels.set(now, RecordingLabels.NONE)
            return listOf(ProtocolCue.Prepare(index, step, step.prepareSeconds))
        }
        return enterRun(now)
    }

    private fun enterRun(now: Long): List<ProtocolCue> {
        val step = steps[stepIndex]
        phase = ProtocolPhase.RUN
        phaseEnd = now + step.seconds * 1000L
        upcomingDone = false
        val segment = ++segmentSeq
        segments += ProtocolSegment(segment, stepIndex, step.id, step.activity, step.location, step.seconds, now, countSteps = step.countSteps, conditions = step.conditions)
        labels.set(now, runLabels(step, segment))
        return listOf(ProtocolCue.Start(stepIndex, step))
    }

    private fun closeSegment(now: Long, status: SegmentStatus) {
        val current = segments.lastOrNull()?.takeIf { it.status == null } ?: return
        segments[segments.lastIndex] = current.copy(end = now, status = status)
    }

    private fun finish(now: Long, completed: Boolean): List<ProtocolCue> {
        finished = true
        labels.set(now, RecordingLabels.NONE)
        return listOf(ProtocolCue.Finished(completed))
    }

    /** Time to announce the next step, 10 s ahead, only during runs of 30 s or more; null if none. */
    private fun upcomingAt(): Long? {
        if (upcomingDone || phase != ProtocolPhase.RUN || stepIndex >= steps.lastIndex) return null
        val step = steps[stepIndex]
        if (step.seconds < 30 || steps[stepIndex + 1].prepareSeconds > 0) return null
        return phaseEnd - UPCOMING_MS
    }

    private fun runLabels(step: ProtocolStep, segment: Int) = RecordingLabels(step.activity, step.location, segment)

    companion object {
        const val UPCOMING_MS = 10_000L
    }
}
