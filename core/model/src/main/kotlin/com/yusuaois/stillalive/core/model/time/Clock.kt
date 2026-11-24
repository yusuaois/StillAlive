package com.yusuaois.stillalive.core.model.time

import kotlinx.coroutines.flow.Flow
import java.time.ZoneId
import kotlin.time.Duration

/**
 * Domain time, the only source of "now" for business logic: real in the LIVE realm, virtual in the REPLAY realm.
 * Infrastructure that needs real elapsed time uses `WallTimeSource`, which plugins and scripts never see.
 */
interface Clock {

    /** Current domain time in epoch milliseconds (UTC). */
    fun now(): Long

    val zone: ZoneId

    /** Suspends until [now] is at least [epochMs]. Returns immediately if that time has already passed. Cancellable. */
    suspend fun awaitUntil(epochMs: Long)

    /**
     * Emits tick boundaries aligned to local midnight (e.g. every 5 min: 00:00, 00:05, …), each once domain time has
     * reached it. The emitted value is the boundary itself (event time), not the possibly later processing time.
     * Missed boundaries (fast-forward, device sleep) are emitted in order.
     */
    fun ticks(period: Duration): Flow<Long>
}
