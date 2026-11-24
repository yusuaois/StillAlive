package com.yusuaois.stillalive.core.common.time

import com.yusuaois.stillalive.core.model.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.time.Instant
import java.time.ZoneId
import kotlin.time.Duration

/**
 * The first tick boundary strictly after [afterEpochMs]. Boundaries are `localMidnight + k * period` within each local
 * day, so hourly ticks fall on full local hours even on DST days (23 or 25 ticks per day); the next local midnight is
 * always a boundary.
 */
fun nextAlignedBoundary(afterEpochMs: Long, period: Duration, zone: ZoneId): Long {
    val periodMs = period.inWholeMilliseconds
    require(periodMs > 0) { "Tick period must be positive, was $period" }
    val date = Instant.ofEpochMilli(afterEpochMs).atZone(zone).toLocalDate()
    val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val nextDayStart = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val k = Math.floorDiv(afterEpochMs - dayStart, periodMs) + 1
    return minOf(dayStart + k * periodMs, nextDayStart)
}

/** Shared implementation of [Clock.ticks] for every clock. */
fun alignedTicks(clock: Clock, period: Duration): Flow<Long> = flow {
    var next = nextAlignedBoundary(clock.now(), period, clock.zone)
    while (true) {
        clock.awaitUntil(next)
        emit(next)
        next = nextAlignedBoundary(next, period, clock.zone)
    }
}
