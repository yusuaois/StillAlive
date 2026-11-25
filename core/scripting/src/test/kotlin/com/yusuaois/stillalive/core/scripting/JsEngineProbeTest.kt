package com.yusuaois.stillalive.core.scripting

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.common.time.SystemWallTimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Runs [JsEngineProbe] on the host JVM (quickjs-kt-jvm ships windows_x64, linux and macOS libraries). */
class JsEngineProbeTest {

    @Test
    fun `quickjs sandbox guarantees hold on the JVM`() = runBlocking {
        val result = JsEngineProbe(SystemWallTimeSource()).run(Dispatchers.Default, timeoutBudgetMs = 500)
        println("JsProbe on JVM: $result")

        assertThat(result.failure).isNull()
        assertThat(result.hostCallResult).isEqualTo(42)
        assertThat(result.loopInterrupted).isTrue()
        assertThat(result.loopInterruptAfterMs).isLessThan(500 + JsProbeResult.INTERRUPT_SLACK_MS)
        assertThat(result.memoryLimitEnforced).isTrue()
        assertThat(result.passed).isTrue()
    }
}
