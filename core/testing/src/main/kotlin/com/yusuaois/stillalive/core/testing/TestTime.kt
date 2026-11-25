package com.yusuaois.stillalive.core.testing

import com.yusuaois.stillalive.core.common.AppDispatchers
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.yield
import kotlin.time.Duration

/** Wall time that only moves when the test calls [advanceBy]; sleepers wake up once their deadline has passed. */
class ManualWallTime : WallTimeSource {
    private val nanos = MutableStateFlow(0L)

    override fun elapsedNanos(): Long = nanos.value

    override suspend fun sleep(duration: Duration) {
        val until = nanos.value + duration.inWholeNanoseconds
        nanos.first { it >= until }
    }

    fun advanceBy(duration: Duration) = nanos.update { it + duration.inWholeNanoseconds }
}

/** Wall time in which every sleep returns at once (after a yield) and moves time forward by its duration. */
class InstantWallTime : WallTimeSource {
    @Volatile
    private var nanos = 0L

    override fun elapsedNanos(): Long = nanos

    override suspend fun sleep(duration: Duration) {
        nanos += duration.inWholeNanoseconds
        yield()
    }
}

/**
 * Runs everything, QuickJS included, on one test dispatcher, so `runTest` controls all coroutines of the code under
 * test and script triggers follow virtual time deterministically.
 */
class TestDispatchers(private val dispatcher: CoroutineDispatcher) : AppDispatchers {
    override val default: CoroutineDispatcher get() = dispatcher
    override val io: CoroutineDispatcher get() = dispatcher
    override fun serial(name: String): CoroutineDispatcher = dispatcher

    override val js: CoroutineDispatcher get() = dispatcher
}
