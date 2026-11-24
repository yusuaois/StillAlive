package com.yusuaois.stillalive.core.common.time

import kotlinx.coroutines.delay
import kotlin.time.Duration

/** Real [WallTimeSource]. One of the two files allowed to read real time (verifyForbiddenApis allowlist). */
class SystemWallTimeSource : WallTimeSource {
    override fun elapsedNanos(): Long = System.nanoTime()

    override suspend fun sleep(duration: Duration) = delay(duration)
}
