package com.yusuaois.stillalive.feature.hydration

import com.yusuaois.stillalive.core.model.text.LocalizedText
import java.time.Instant
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/**
 * Thompson sampling (Beta-Bernoulli, prior shared across situations) that sends a due drink reminder now or waits for
 * a good moment, per activity × screen situation; the reward is the round being answered. A guard pauses the policy
 * for [GUARD_PAUSE] when it is answered more than [GUARD_MARGIN] less often than sending at once.
 */
object AdaptiveTiming {
    enum class Arm(val label: LocalizedText) {
        NOW(LocalizedText.of("Now", "Sofort", "立即")),
        WAIT(LocalizedText.of("Wait for a moment", "Auf Moment warten", "等待时机")),
    }

    enum class Activity(val label: LocalizedText) {
        SITTING(LocalizedText.of("Sitting", "Sitzend", "坐着")),
        STANDING(LocalizedText.of("Standing", "Stehend", "站着")),
        WALKING(LocalizedText.of("Walking", "Gehend", "行走")),
    }

    enum class Screen(val label: LocalizedText) {
        OFF(LocalizedText.of("screen off", "Bildschirm aus", "熄屏")),
        ON(LocalizedText.of("screen on", "Bildschirm an", "亮屏")),
    }

    /** Time of day logged with each decision; not part of the situation. */
    enum class Period { MORNING, MIDDAY, AFTERNOON, EVENING }

    /** Who decided: the policy, or the guard's pause (`mode` of the timing events). */
    enum class Mode(val id: String) { POLICY("policy"), PAUSED("paused") }

    /** What released a waiting reminder (`hydration.timing_outcome.moment`). */
    enum class Moment(val id: String) { NOW("now"), GOT_UP("got_up"), SCREEN("screen"), DEADLINE("deadline") }

    data class Situation(val activity: Activity, val screen: Screen) {
        val key: String get() = "${activity.name}_${screen.name}"

        val label: LocalizedText
            get() = LocalizedText(LocalizedText.LANGUAGES.associateWith { "${activity.label.resolve(it)} · ${screen.label.resolve(it)}" })
    }

    val SITUATIONS: List<Situation> = Activity.entries.flatMap { a -> Screen.entries.map { s -> Situation(a, s) } }

    data class Outcome(val situation: String, val arm: Arm, val answered: Boolean)

    data class Decision(val situation: Situation, val arm: Arm, val samples: Map<Arm, Double>, val mode: Mode = Mode.POLICY)

    /** One check of the guard: the policy's [rounds], their [answered] share and what "now" is [expectedNow] to give. */
    data class GuardCheck(val rounds: Int, val answered: Double, val expectedNow: Double) {
        val trips: Boolean get() = answered < expectedNow - GUARD_MARGIN
    }

    /** Weight of the shared prior, in pseudo-rounds. */
    const val PRIOR_WEIGHT = 4.0

    val HISTORY: Duration = 28.days

    /** Rounds decided by the policy per guard check. */
    const val GUARD_ROUNDS = 60

    /** Tolerated drop of the answered share (0–1) below the estimate for sending at once. */
    const val GUARD_MARGIN = 0.10

    val GUARD_PAUSE: Duration = 7.days

    /** Choices of the maximum wait, in minutes. */
    val MAX_WAIT_CHOICES = listOf(10, 15, 20)

    fun period(at: Long, zone: ZoneId): Period = when (Instant.ofEpochMilli(at).atZone(zone).hour) {
        in 0..10 -> Period.MORNING
        in 11..13 -> Period.MIDDAY
        in 14..17 -> Period.AFTERNOON
        else -> Period.EVENING
    }

    /** Beta(α, β) of [arm] in [situation]: the shared prior plus the situation's own rounds. */
    fun posterior(situation: String, arm: Arm, history: List<Outcome>): Pair<Double, Double> {
        val all = history.filter { it.arm == arm }
        val shared = (all.count { it.answered } + 1.0) / (all.size + 2.0)
        val here = all.filter { it.situation == situation }
        return (1.0 + PRIOR_WEIGHT * shared + here.count { it.answered }) to (1.0 + PRIOR_WEIGHT * (1 - shared) + here.count { !it.answered })
    }

    /** The estimated response rate (posterior mean). */
    fun estimate(situation: String, arm: Arm, history: List<Outcome>): Double =
        posterior(situation, arm, history).let { (a, b) -> a / (a + b) }

    /** Compares the answered share of the policy's [recent] rounds with the mean estimate of "now" from [history]. */
    fun guardCheck(recent: List<Outcome>, history: List<Outcome>): GuardCheck {
        require(recent.isNotEmpty()) { "No rounds to check" }
        val expectedNow = recent.map { estimate(it.situation, Arm.NOW, history) }.average()
        return GuardCheck(recent.size, recent.count { it.answered }.toDouble() / recent.size, expectedNow)
    }

    /** Thompson sampling: one draw per allowed way, the largest wins. */
    fun decide(situation: Situation, history: List<Outcome>, arms: List<Arm>, random: Random): Decision {
        require(arms.isNotEmpty()) { "No way of sending" }
        val samples = arms.associateWith { arm -> posterior(situation.key, arm, history).let { (a, b) -> beta(a, b, random) } }
        return Decision(situation, samples.maxBy { it.value }.key, samples)
    }

    private fun beta(a: Double, b: Double, random: Random): Double {
        val x = gamma(a, random)
        val y = gamma(b, random)
        return x / (x + y)
    }

    /** Draws from Gamma(shape, 1) with the Marsaglia–Tsang method. */
    private fun gamma(shape: Double, random: Random): Double {
        if (shape < 1.0) return gamma(shape + 1.0, random) * random.nextDouble().pow(1.0 / shape)
        val d = shape - 1.0 / 3.0
        val c = 1.0 / sqrt(9.0 * d)
        while (true) {
            var x: Double
            var v: Double
            do {
                x = normal(random)
                v = 1.0 + c * x
            } while (v <= 0)
            v = v * v * v
            val u = random.nextDouble()
            if (u < 1 - 0.0331 * x * x * x * x || ln(u) < 0.5 * x * x + d * (1 - v + ln(v))) return d * v
        }
    }

    /** Draws a standard normal value (Box–Muller). */
    private fun normal(random: Random): Double {
        val u1 = random.nextDouble().coerceAtLeast(1e-12)
        val u2 = random.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2 * Math.PI * u2)
    }
}
