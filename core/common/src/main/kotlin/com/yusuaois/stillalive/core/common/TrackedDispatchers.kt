package com.yusuaois.stillalive.core.common

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlin.coroutines.CoroutineContext

/**
 * Dispatchers that count dispatched, unfinished tasks, so a virtual-time simulation can [awaitIdle] after each clock
 * step. With [serialized], everything except [js] shares one serial dispatcher, which makes runs deterministic.
 */
class TrackedDispatchers(private val delegate: AppDispatchers, serialized: Boolean = false) : AppDispatchers {
    private val lock = Any()
    private var inFlight = 0
    private val idle = MutableStateFlow(true)
    private val shared: CoroutineDispatcher? = if (serialized) Tracking(delegate.serial("session")) else null

    override val default: CoroutineDispatcher = shared ?: Tracking(delegate.default)
    override val io: CoroutineDispatcher = shared ?: Tracking(delegate.io)
    override fun serial(name: String): CoroutineDispatcher = shared ?: Tracking(delegate.serial(name))
    override val js: CoroutineDispatcher by lazy { Tracking(delegate.js) }

    /** Suspends until no dispatched task is pending or running. Call it from a coroutine on another dispatcher. */
    suspend fun awaitIdle() {
        while (true) {
            idle.first { it }
            if (synchronized(lock) { inFlight == 0 }) return
        }
    }

    val pending: Int get() = synchronized(lock) { inFlight }

    private fun begin() = synchronized(lock) {
        if (inFlight++ == 0) idle.value = false
    }

    private fun end() = synchronized(lock) {
        if (--inFlight == 0) idle.value = true
    }

    private inner class Tracking(private val target: CoroutineDispatcher) : CoroutineDispatcher() {
        override fun isDispatchNeeded(context: CoroutineContext): Boolean = target.isDispatchNeeded(context)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            begin()
            try {
                target.dispatch(context) {
                    try {
                        block.run()
                    } finally {
                        end()
                    }
                }
            } catch (e: Throwable) {
                end()
                throw e
            }
        }

        override fun toString(): String = "Tracked($target)"
    }
}
