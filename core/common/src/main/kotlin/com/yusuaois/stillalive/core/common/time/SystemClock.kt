package com.yusuaois.stillalive.core.common.time

import com.yusuaois.stillalive.core.model.time.Clock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import java.time.ZoneId
import kotlin.time.Duration

/**
 * Real domain time for the LIVE realm; one of the few files allowed to read real time. [awaitUntil] sleeps in slices
 * of at most [MAX_SLICE_MS] and re-checks [now], so a wall-clock change or Doze never makes it wait far too long.
 */
class SystemClock(
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault,
) : Clock {

    override fun now(): Long = System.currentTimeMillis()

    override val zone: ZoneId
        get() = zoneProvider()

    override suspend fun awaitUntil(epochMs: Long) {
        while (true) {
            val remaining = epochMs - now()
            if (remaining <= 0) return
            delay(remaining.coerceAtMost(MAX_SLICE_MS))
        }
    }

    override fun ticks(period: Duration): Flow<Long> = alignedTicks(this, period)

    companion object {
        const val MAX_SLICE_MS: Long = 60_000
    }
}
