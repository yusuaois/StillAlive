package com.yusuaois.stillalive.core.common

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

/** Injected coroutine dispatchers, replaceable in tests. */
interface AppDispatchers {
    val default: CoroutineDispatcher
    val io: CoroutineDispatcher

    /**
     * A dispatcher that runs at most one task at a time — for actors (ReminderEngine), the sensing pipeline and each
     * plugin, so that their code never runs concurrently with itself.
     */
    fun serial(name: String): CoroutineDispatcher

    /** The single thread for every QuickJS runtime: runtimes are not thread-safe and bound to their creating thread. */
    val js: CoroutineDispatcher
}

class DefaultAppDispatchers : AppDispatchers {
    override val default: CoroutineDispatcher = Dispatchers.Default
    override val io: CoroutineDispatcher = Dispatchers.IO
    override fun serial(name: String): CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1, name)

    override val js: CoroutineDispatcher by lazy {
        Executors.newSingleThreadExecutor { task -> Thread(task, "js").apply { isDaemon = true } }.asCoroutineDispatcher()
    }
}
