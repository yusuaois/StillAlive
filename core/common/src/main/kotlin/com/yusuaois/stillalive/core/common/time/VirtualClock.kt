package com.yusuaois.stillalive.core.common.time

import com.yusuaois.stillalive.core.model.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.time.ZoneId
import kotlin.time.Duration

/**
 * Virtual domain time for replay and tests. Time only moves when [advanceTo] / [advanceBy] is called — by the replay
 * driver (as the watermark of processed sensor data) or by a test. It never goes backwards.
 */
class VirtualClock(
    startEpochMs: Long,
    override val zone: ZoneId,
) : Clock {

    private val current = MutableStateFlow(startEpochMs)

    private val waiters = java.util.TreeMap<Long, Int>()

    val nowFlow: StateFlow<Long> = current.asStateFlow()

    override fun now(): Long = current.value

    /** Returns the earliest deadline after now that a coroutine waits for, so a simulation can jump straight to it. */
    fun nextWakeup(): Long? = synchronized(waiters) { waiters.higherKey(current.value) }

    /** Moves time forward to [epochMs]; waiting coroutines whose deadline has been reached resume. */
    fun advanceTo(epochMs: Long) {
        current.update { now ->
            require(epochMs >= now) { "VirtualClock is monotonic: cannot go back from $now to $epochMs" }
            epochMs
        }
    }

    fun advanceBy(duration: Duration) {
        require(!duration.isNegative()) { "Cannot advance by a negative duration: $duration" }
        advanceTo(now() + duration.inWholeMilliseconds)
    }

    override suspend fun awaitUntil(epochMs: Long) {
        if (current.value >= epochMs) return
        synchronized(waiters) { waiters.merge(epochMs, 1, Int::plus) }
        try {
            current.first { it >= epochMs }
        } finally {
            synchronized(waiters) { waiters.computeIfPresent(epochMs) { _, n -> if (n > 1) n - 1 else null } }
        }
    }

    override fun ticks(period: Duration): Flow<Long> = alignedTicks(this, period)
}
