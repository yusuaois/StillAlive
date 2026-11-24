package com.yusuaois.stillalive.core.sensing.replay

import com.yusuaois.stillalive.core.common.time.VirtualClock
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.model.data.MotionFrames
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlin.math.floor
import kotlin.time.Duration.Companion.milliseconds

/** Replay speeds of the debug page; [UNPACED] runs as fast as the pipeline allows (tests, fast-forward). */
enum class ReplaySpeed(val factor: Double) {
    X1(1.0), X10(10.0), X60(60.0), X120(120.0), UNPACED(Double.POSITIVE_INFINITY)
}

/** Progress of a replay: virtual time, frame position, speed, play state and a pending fast-forward target. */
data class ReplayState(
    val scenarioId: String,
    val virtualNow: Long,
    val frame: Int,
    val totalFrames: Int,
    val speed: ReplaySpeed,
    val playing: Boolean,
    val fastForwardTo: Long?,
    val finished: Boolean,
) {
    val progress: Double get() = if (totalFrames == 0) 1.0 else frame.toDouble() / totalFrames
}

/**
 * Plays a composed scenario on a [VirtualClock]: hands `speed × tick` of frames to the consumer, then advances the
 * clock to the block's end, so timers never run ahead of their data. Seeking forward fast-forwards unpaced; unpaced
 * blocks of [unpacedBlockFrames] are followed by [settle], which waits until the session has processed them.
 */
class ReplayDriver(
    private val composed: ComposedScenario,
    private val startEpochMs: Long,
    private val clock: VirtualClock,
    private val wallTime: WallTimeSource,
    initialSpeed: ReplaySpeed = ReplaySpeed.X60,
    private val tickMs: Long = 20,
    private val maxBlockFrames: Int = 3_000,
    private val unpacedBlockFrames: Int = 256,
    private val settle: suspend () -> Unit = {},
) {
    private val mutableState = MutableStateFlow(
        ReplayState(composed.scenario.id, startEpochMs, 0, composed.totalFrames, initialSpeed, playing = true, fastForwardTo = null, finished = false),
    )
    val state: StateFlow<ReplayState> = mutableState.asStateFlow()

    init {
        require(clock.now() <= startEpochMs) { "The virtual clock must not be ahead of the scenario start" }
    }

    fun setSpeed(speed: ReplaySpeed) = mutableState.update { it.copy(speed = speed) }
    fun pause() = mutableState.update { it.copy(playing = false) }
    fun resume() = mutableState.update { it.copy(playing = true) }

    /** Fast-forwards to [virtualEpochMs]; targets in the past are ignored (restart the scenario instead). */
    fun seekTo(virtualEpochMs: Long) = mutableState.update {
        if (virtualEpochMs <= it.virtualNow) it else it.copy(fastForwardTo = minOf(virtualEpochMs, endEpochMs))
    }

    val endEpochMs: Long get() = startEpochMs + composed.totalFrames * MotionFrames.PERIOD_MS

    /** Runs until the end of the scenario; cancel the coroutine to stop. */
    suspend fun run(consumer: suspend (MotionFrames) -> Unit) {
        clock.advanceTo(startEpochMs)
        var frame = 0
        var due = 0.0
        var lastWall = wallTime.elapsedNanos()
        while (frame < composed.totalFrames) {
            val s = mutableState.value
            if (!s.playing && s.fastForwardTo == null) {
                mutableState.first { it.playing || it.fastForwardTo != null }
                lastWall = wallTime.elapsedNanos()
                due = 0.0
                continue
            }
            val remaining = composed.totalFrames - frame
            val unpaced = s.fastForwardTo != null || s.speed == ReplaySpeed.UNPACED
            val count = when {
                s.fastForwardTo != null -> {
                    val targetFrame = ((s.fastForwardTo - startEpochMs) / MotionFrames.PERIOD_MS).toInt()
                    (targetFrame - frame).coerceIn(1, minOf(unpacedBlockFrames, remaining))
                }
                s.speed == ReplaySpeed.UNPACED -> minOf(unpacedBlockFrames, remaining)
                else -> {
                    val now = wallTime.elapsedNanos()
                    due += (now - lastWall) / 1e6 * s.speed.factor / MotionFrames.PERIOD_MS
                    lastWall = now
                    val whole = floor(due).toInt().coerceAtMost(minOf(maxBlockFrames, remaining))
                    due -= whole
                    whole
                }
            }
            if (count > 0) {
                consumer(composed.read(frame, count, startEpochMs + frame * MotionFrames.PERIOD_MS))
                frame += count
                val watermark = startEpochMs + frame * MotionFrames.PERIOD_MS
                clock.advanceTo(watermark)
                mutableState.update {
                    val reached = it.fastForwardTo != null && watermark >= it.fastForwardTo
                    it.copy(virtualNow = watermark, frame = frame, fastForwardTo = if (reached) null else it.fastForwardTo)
                }
                if (unpaced) settle()
            }
            val current = mutableState.value
            if (current.fastForwardTo == null && current.speed != ReplaySpeed.UNPACED && frame < composed.totalFrames) {
                wallTime.sleep(tickMs.milliseconds)
            }
        }
        mutableState.update { it.copy(finished = true, playing = false) }
    }
}
