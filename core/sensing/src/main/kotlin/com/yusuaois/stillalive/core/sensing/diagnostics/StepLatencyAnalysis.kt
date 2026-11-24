package com.yusuaois.stillalive.core.sensing.diagnostics

import kotlinx.serialization.Serializable

/** One `TYPE_STEP_COUNTER` event: sensor timestamp, arrival in the app (both `elapsedRealtimeNanos`), cumulative value. */
@Serializable
data class StepCounterEvent(val eventNanos: Long, val arrivalNanos: Long, val value: Long)

/**
 * The walking rule (≥ [threshold] steps within the last [windowS] s) evaluated on step-detector timestamps (truth) and
 * on the step counter as the app sees it (known only from arrival). Times are seconds since the test start.
 */
@Serializable
data class WalkingRuleCheck(
    val windowS: Int,
    val threshold: Int,
    val truthOnsetS: Double?,
    val appOnsetS: Double?,
    val onsetDelayS: Double?,
    val truthOffsetS: Double?,
    val appOffsetS: Double?,
    val offsetDelayS: Double?,
)

/**
 * Update behaviour of the hardware step counter during a short walk; the step detector, when present (else
 * [detectorSteps] is null), is the reference. [baselineAtStart]: the first counter event arrived within 3 s.
 */
@Serializable
data class StepLatencyStats(
    val durationS: Double,
    val detectorSteps: Int?,
    val counterEvents: Int,
    val counterSteps: Long?,
    val baselineAtStart: Boolean,
    val updateIntervalP50S: Double?,
    val updateIntervalMaxS: Double?,
    val deliveryDelayP50Ms: Double?,
    val deliveryDelayP95Ms: Double?,
    val deliveryDelayMaxMs: Double?,
    val firstStepToFirstUpdateS: Double?,
    val lastStepToFinalUpdateS: Double?,
    val walkingRule: WalkingRuleCheck?,
)

/** Computes [StepLatencyStats] from step-detector timestamps and step-counter events of one test. */
object StepLatencyAnalysis {
    private const val BASELINE_WINDOW_NANOS = 3_000_000_000L
    private const val STEP_NANOS = 500_000_000L

    fun analyze(
        startNanos: Long,
        endNanos: Long,
        detectorNanos: LongArray?,
        counter: List<StepCounterEvent>,
        windowS: Int = 60,
        threshold: Int = 20,
    ): StepLatencyStats {
        val events = counter.sortedBy { it.arrivalNanos }
        val first = events.firstOrNull()
        val baselineAtStart = first != null && first.arrivalNanos - startNanos <= BASELINE_WINDOW_NANOS
        val increments = events.zipWithNext().filter { (a, b) -> b.value > a.value }.map { it.second }
        val arrivalIntervals = increments.zipWithNext { a, b -> (b.arrivalNanos - a.arrivalNanos) / 1e9 }.sorted().toDoubleArray()
        val delays = (if (baselineAtStart) events.drop(1) else events).map { (it.arrivalNanos - it.eventNanos) / 1e6 }.sorted().toDoubleArray()
        val steps = detectorNanos?.sortedArray()
        val finalValue = events.lastOrNull()?.value
        val finalArrival = events.firstOrNull { it.value == finalValue }?.arrivalNanos
        return StepLatencyStats(
            durationS = Stats.round((endNanos - startNanos) / 1e9, 1),
            detectorSteps = steps?.size,
            counterEvents = events.size,
            counterSteps = if (first != null && finalValue != null) finalValue - first.value else null,
            baselineAtStart = baselineAtStart,
            updateIntervalP50S = arrivalIntervals.takeIf { it.isNotEmpty() }?.let { Stats.round(Stats.percentile(it, 50.0), 2) },
            updateIntervalMaxS = arrivalIntervals.takeIf { it.isNotEmpty() }?.let { Stats.round(it.last(), 2) },
            deliveryDelayP50Ms = delays.takeIf { it.isNotEmpty() }?.let { Stats.round(Stats.percentile(it, 50.0), 1) },
            deliveryDelayP95Ms = delays.takeIf { it.isNotEmpty() }?.let { Stats.round(Stats.percentile(it, 95.0), 1) },
            deliveryDelayMaxMs = delays.takeIf { it.isNotEmpty() }?.let { Stats.round(it.last(), 1) },
            firstStepToFirstUpdateS = if (steps != null && steps.isNotEmpty() && increments.isNotEmpty()) {
                Stats.round((increments.first().arrivalNanos - steps.first()) / 1e9, 2)
            } else null,
            lastStepToFinalUpdateS = if (steps != null && steps.isNotEmpty() && increments.isNotEmpty() && finalArrival != null) {
                Stats.round((finalArrival - steps.last()) / 1e9, 2)
            } else null,
            walkingRule = walkingRule(startNanos, endNanos, steps, events, windowS, threshold),
        )
    }

    private fun walkingRule(
        startNanos: Long, endNanos: Long, steps: LongArray?, events: List<StepCounterEvent>, windowS: Int, threshold: Int,
    ): WalkingRuleCheck? {
        if (events.size < 2 && steps == null) return null
        val windowNanos = windowS * 1_000_000_000L
        val deltas = events.zipWithNext().mapNotNull { (a, b) -> if (b.value > a.value) b to (b.value - a.value) else null }
        val truth = BooleanArray(((endNanos - startNanos) / STEP_NANOS + 1).toInt())
        val app = BooleanArray(truth.size)
        for (i in truth.indices) {
            val t = startNanos + i * STEP_NANOS
            if (steps != null) truth[i] = steps.count { it > t - windowNanos && it <= t } >= threshold
            app[i] = deltas.filter { (e, _) -> e.arrivalNanos <= t && e.eventNanos > t - windowNanos && e.eventNanos <= t }.sumOf { it.second } >= threshold
        }
        fun onset(flags: BooleanArray) = flags.indexOfFirst { it }.takeIf { it >= 0 }
        fun offset(flags: BooleanArray, from: Int?) = from?.let { f -> (f until flags.size).firstOrNull { !flags[it] } }
        fun seconds(index: Int?) = index?.let { Stats.round(it * STEP_NANOS / 1e9, 1) }
        val truthOn = if (steps != null) onset(truth) else null
        val appOn = onset(app)
        val truthOff = offset(truth, truthOn)
        val appOff = offset(app, appOn)
        return WalkingRuleCheck(
            windowS = windowS, threshold = threshold,
            truthOnsetS = seconds(truthOn), appOnsetS = seconds(appOn),
            onsetDelayS = if (truthOn != null && appOn != null) seconds(appOn - truthOn) else null,
            truthOffsetS = seconds(truthOff), appOffsetS = seconds(appOff),
            offsetDelayS = if (truthOff != null && appOff != null) seconds(appOff - truthOff) else null,
        )
    }
}
