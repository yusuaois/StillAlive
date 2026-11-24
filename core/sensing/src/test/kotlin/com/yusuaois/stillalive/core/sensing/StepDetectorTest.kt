package com.yusuaois.stillalive.core.sensing

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.sensing.steps.StepDetector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class StepDetectorTest {

    @Test
    fun `steps match the Python reference on replay segments`() {
        val golden = Json.parseToJsonElement(javaClass.getResource("/steps_golden.json")!!.readText()).jsonObject
        val params = golden.getValue("parameters").jsonObject
        assertThat(params.getValue("threshold").jsonPrimitive.double).isEqualTo(StepDetector.THRESHOLD)
        assertThat(params.getValue("confirmSteps").jsonPrimitive.int).isEqualTo(StepDetector.CONFIRM_STEPS)
        val cases = golden.getValue("cases").jsonArray
        assertThat(cases).hasSize(8)
        var walkingSteps = 0
        for (case in cases.map { it.jsonObject }) {
            val detector = StepDetector()
            val found = mutableListOf<Long>()
            case.getValue("acc").jsonArray.forEachIndexed { i, row ->
                val v = row.jsonArray.map { it.jsonPrimitive.double }
                found += detector.push(i * StepDetector.FRAME_MS, v[0], v[1], v[2])
            }
            val expected = case.getValue("stepFrames").jsonArray.map { it.jsonPrimitive.int.toLong() }
            assertThat(found.map { it / StepDetector.FRAME_MS }).containsExactlyElementsIn(expected).inOrder()
            if (case.getValue("activity").jsonPrimitive.content == "WALKING") walkingSteps += found.size
        }
        assertThat(walkingSteps).isGreaterThan(20)
    }

    @Test
    fun `a single bump is no step, a regular rhythm is`() {
        val bump = StepDetector()
        val bumped = (0 until 500).flatMap { i -> bump.push(i * 20L, 0.0, 9.81 + if (i in 100..104) 4.0 else 0.0, 0.0) }
        assertThat(bumped).isEmpty()
        val walk = StepDetector()
        val steps = (0 until 500).flatMap { i -> walk.push(i * 20L, 0.0, 9.81 + 3.0 * sin(2 * PI * 1.8 * i * 0.02), 0.0) }
        assertThat(steps.size).isIn(15..19)
        assertThat(steps.zipWithNext { a, b -> b - a }.all { it >= StepDetector.MIN_INTERVAL_MS }).isTrue()
    }
}
