package com.yusuaois.stillalive.core.scripting

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.binding.function
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.cancellation.CancellationException

/** Result of [JsEngineProbe.run], shown on the debug page; [passed] when binding, loop interrupt and memory cap work. */
data class JsProbeResult(
    val engineVersion: String,
    val hostCallResult: Int,
    val loopInterrupted: Boolean,
    val loopInterruptedBy: String?,
    val loopInterruptAfterMs: Long,
    val timeoutBudgetMs: Long,
    val memoryLimitEnforced: Boolean,
    val memoryError: String?,
    val failure: String? = null,
) {
    val passed: Boolean
        get() = failure == null &&
            hostCallResult == 42 &&
            loopInterrupted &&
            loopInterruptAfterMs < timeoutBudgetMs + INTERRUPT_SLACK_MS &&
            memoryLimitEnforced

    companion object {
        const val INTERRUPT_SLACK_MS = 1_500L
    }
}

/**
 * Diagnostics: checks on the current platform (JVM or Android) that quickjs-kt loads its native library, calls a
 * Kotlin binding, interrupts an infinite loop within the evaluation timeout and enforces the memory limit.
 */
class JsEngineProbe(private val wallTime: WallTimeSource) {

    suspend fun run(jobDispatcher: CoroutineDispatcher, timeoutBudgetMs: Long = 500): JsProbeResult {
        val js = try {
            QuickJs.create(jobDispatcher)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            return failed(timeoutBudgetMs, "QuickJs.create failed: $e")
        }
        try {
            js.memoryLimit = MEMORY_LIMIT_BYTES
            js.maxStackSize = STACK_LIMIT_BYTES
            js.function("hostAdd") { args -> (args[0] as Number).toInt() + (args[1] as Number).toInt() }
            val sum = (js.evaluate<Any?>("hostAdd(40, 2)") as Number).toInt()

            js.evaluationTimeoutMillis = timeoutBudgetMs
            val start = wallTime.elapsedNanos()
            var interruptedBy: String? = null
            try {
                js.evaluate<Any?>("for (;;) {}")
            } catch (e: QuickJsException) {
                interruptedBy = e::class.simpleName + ": " + e.message
            }
            val interruptAfterMs = (wallTime.elapsedNanos() - start) / 1_000_000

            js.evaluationTimeoutMillis = MEMORY_TEST_TIMEOUT_MS
            var memoryError: String? = null
            try {
                js.evaluate<Any?>("const chunks = []; for (;;) { chunks.push(new Array(65536).fill(1.5)); }")
            } catch (e: QuickJsException) {
                memoryError = e::class.simpleName + ": " + e.message
            }

            return JsProbeResult(
                engineVersion = js.version,
                hostCallResult = sum,
                loopInterrupted = interruptedBy != null,
                loopInterruptedBy = interruptedBy,
                loopInterruptAfterMs = interruptAfterMs,
                timeoutBudgetMs = timeoutBudgetMs,
                memoryLimitEnforced = memoryError?.contains("memory", ignoreCase = true) == true,
                memoryError = memoryError,
            )
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            return failed(timeoutBudgetMs, e.toString())
        } finally {
            js.close()
        }
    }

    private fun failed(timeoutBudgetMs: Long, reason: String) = JsProbeResult(
        engineVersion = "?", hostCallResult = -1, loopInterrupted = false, loopInterruptedBy = null,
        loopInterruptAfterMs = -1, timeoutBudgetMs = timeoutBudgetMs, memoryLimitEnforced = false,
        memoryError = null, failure = reason,
    )

    private companion object {
        const val MEMORY_LIMIT_BYTES = 16L * 1024 * 1024
        const val STACK_LIMIT_BYTES = 512L * 1024
        const val MEMORY_TEST_TIMEOUT_MS = 10_000L
    }
}
