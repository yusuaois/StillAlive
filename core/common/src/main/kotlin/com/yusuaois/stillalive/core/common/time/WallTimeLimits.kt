package com.yusuaois.stillalive.core.common.time

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlin.time.Duration

/**
 * Runs [block] but gives up after [limit] of wall time and returns null — for infrastructure that must not hang
 * (broadcast receivers have about 10 s, workers should not idle). Not for domain logic, which uses the `Clock`.
 */
suspend fun <T : Any> WallTimeSource.within(limit: Duration, block: suspend () -> T): T? = coroutineScope {
    val work = async { block() }
    val timer = async { sleep(limit) }
    select<T?> {
        work.onAwait { it }
        timer.onAwait { null }
    }.also {
        work.cancel()
        timer.cancel()
    }
}
