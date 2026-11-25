package com.yusuaois.stillalive.feature.hydration

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/** The policy's posterior and guard equal the offline Python evaluation (`ml/adaptive_timing.py --golden`). */
class AdaptiveTimingGoldenTest {
    @Test
    fun `posterior equals the python evaluation`() {
        val text = javaClass.getResource("/adaptive_timing_golden.json")!!.readText()
        val root = Json.parseToJsonElement(text).jsonObject
        assertThat(root.getValue("priorWeight").jsonPrimitive.double).isEqualTo(AdaptiveTiming.PRIOR_WEIGHT)
        var checked = 0
        for (case in root.getValue("cases").jsonArray) {
            val history = case.jsonObject.getValue("history").jsonArray.map { h ->
                val (situation, arm, answered) = h.jsonArray.map { it.jsonPrimitive }
                AdaptiveTiming.Outcome(situation.content, AdaptiveTiming.Arm.valueOf(arm.content), answered.boolean)
            }
            for (q in case.jsonObject.getValue("queries").jsonArray) {
                val o = q.jsonObject
                val (alpha, beta) = AdaptiveTiming.posterior(
                    o.getValue("situation").jsonPrimitive.content, AdaptiveTiming.Arm.valueOf(o.getValue("arm").jsonPrimitive.content), history,
                )
                assertThat(alpha).isWithin(1e-9).of(o.getValue("alpha").jsonPrimitive.double)
                assertThat(beta).isWithin(1e-9).of(o.getValue("beta").jsonPrimitive.double)
                checked++
            }
        }
        assertThat(checked).isEqualTo(6 * AdaptiveTiming.SITUATIONS.size * AdaptiveTiming.Arm.entries.size)
    }

    @Test
    fun `guard equals the python evaluation`() {
        val root = Json.parseToJsonElement(javaClass.getResource("/adaptive_timing_golden.json")!!.readText()).jsonObject
        val guard = root.getValue("guard").jsonObject
        assertThat(guard.getValue("rounds").jsonPrimitive.int).isEqualTo(AdaptiveTiming.GUARD_ROUNDS)
        assertThat(guard.getValue("margin").jsonPrimitive.double).isEqualTo(AdaptiveTiming.GUARD_MARGIN)
        assertThat(guard.getValue("pauseDays").jsonPrimitive.int.toLong()).isEqualTo(AdaptiveTiming.GUARD_PAUSE.inWholeDays)
        fun outcomes(name: String, case: JsonObject) = case.getValue(name).jsonArray.map { h ->
            val (situation, arm, answered) = h.jsonArray.map { it.jsonPrimitive }
            AdaptiveTiming.Outcome(situation.content, AdaptiveTiming.Arm.valueOf(arm.content), answered.boolean)
        }
        val cases = guard.getValue("cases").jsonArray.map { it.jsonObject }
        for (case in cases) {
            val check = AdaptiveTiming.guardCheck(outcomes("recent", case), outcomes("history", case))
            assertThat(check.expectedNow).isWithin(1e-9).of(case.getValue("expectedNow").jsonPrimitive.double)
            assertThat(check.answered).isWithin(1e-9).of(case.getValue("answered").jsonPrimitive.double)
            assertThat(check.trips).isEqualTo(case.getValue("trips").jsonPrimitive.boolean)
        }
        assertThat(cases.map { it.getValue("trips").jsonPrimitive.boolean }.toSet()).containsExactly(true, false)
    }
}
