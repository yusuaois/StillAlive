package com.yusuaois.stillalive.core.common.time

import kotlin.time.Duration

/**
 * Monotonic **real** time for infrastructure only: replay pacing, UI refresh throttling, the script watchdog and the
 * plugin start-up watchdog. Business logic uses the domain `Clock`; plugins and scripts never get this.
 */
interface WallTimeSource {
    /** Monotonic nanoseconds; only differences are meaningful. */
    fun elapsedNanos(): Long

    /** Suspends for [duration] of real time. */
    suspend fun sleep(duration: Duration)
}
