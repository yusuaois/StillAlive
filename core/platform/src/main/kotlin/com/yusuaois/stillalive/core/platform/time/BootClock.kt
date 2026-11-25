package com.yusuaois.stillalive.core.platform.time

import android.os.SystemClock

/**
 * Android boot time bases, allowlisted in the forbidden-API check: anchoring `SensorEvent.timestamp` to epoch time and
 * device diagnostics only. Business code reads time only from the injected Clock.
 */
object BootClock {
    fun elapsedRealtimeNanos(): Long = SystemClock.elapsedRealtimeNanos()

    fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()

    /** Time since boot without deep sleep. */
    fun uptimeMs(): Long = SystemClock.uptimeMillis()
}
