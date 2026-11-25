package com.yusuaois.stillalive.feature.safety

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.ceil

/**
 * The user's routine learned from the signs of life, indexed [group][slot] (group 0 = working days, 1 = weekend; 48
 * slots of 30 min): the probability of being awake and the high quantile of normal silences (ms, null without data).
 */
class Routine(
    val activeProbability: Array<DoubleArray>,
    val silenceQuantile: Array<Array<Long?>>,
    val days: IntArray,
) {
    fun isActive(at: Long, zone: ZoneId): Boolean = activeProbability[group(at, zone)][slot(at, zone)] >= SafetyDefaults.ACTIVE_PROBABILITY

    /** Silence after which the check starts: max(minimum, the normal silences of this slot). */
    fun threshold(at: Long, zone: ZoneId, minimum: Long): Long = maxOf(minimum, silenceQuantile[group(at, zone)][slot(at, zone)] ?: 0L)

    /** The usual active hours per group, for the safety page ("usually active 07:00–22:30"). */
    fun activeHours(group: Int): Pair<LocalTime, LocalTime>? {
        val slots = (0 until SLOTS).filter { activeProbability[group][it] >= SafetyDefaults.ACTIVE_PROBABILITY }
        if (slots.isEmpty()) return null
        return LocalTime.of(0, 0).plusMinutes(slots.first() * 30L) to LocalTime.of(0, 0).plusMinutes((slots.last() + 1) * 30L).let { if (it == LocalTime.MIDNIGHT) LocalTime.MAX.withNano(0).withSecond(0) else it }
    }

    companion object {
        const val SLOTS = 48
        private const val SLOT_MS = 30 * 60_000L

        fun group(at: Long, zone: ZoneId): Int = when (Instant.ofEpochMilli(at).atZone(zone).dayOfWeek) {
            DayOfWeek.SATURDAY, DayOfWeek.SUNDAY -> 1
            else -> 0
        }

        fun slot(at: Long, zone: ZoneId): Int = Instant.ofEpochMilli(at).atZone(zone).toLocalTime().let { it.hour * 2 + it.minute / 30 }

        private fun inDefault(slot: Int, start: LocalTime, end: LocalTime): Boolean {
            val minute = slot * 30
            val s = start.hour * 60 + start.minute
            val e = end.hour * 60 + end.minute
            return if (s <= e) minute in s until e else minute >= s || minute < e
        }

        /**
         * Learns from the sign-of-life times [signals] of the whole days before [now] in the learning window; a slot is
         * awake between the day's first and last sign, and the default hours weigh like [SafetyDefaults.PRIOR_DAYS] days.
         * Silences are sampled per active slot and cut at the end of the usual active time.
         */
        fun learn(signals: List<Long>, now: Long, zone: ZoneId, defaultStart: LocalTime, defaultEnd: LocalTime): Routine {
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val first = today.minusDays(SafetyDefaults.LEARNING_WINDOW.inWholeDays)
            val byDay = signals.sorted().groupBy { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
                .filterKeys { it >= first && it < today }
            val counts = Array(2) { IntArray(SLOTS) }
            val days = IntArray(2)
            for ((date, times) in byDay) {
                val start = dayStart(date, zone)
                val g = group(start, zone)
                days[g]++
                for (s in 0 until SLOTS) {
                    val middle = start + s * SLOT_MS + SLOT_MS / 2
                    if (middle >= times.first() && middle <= times.last()) counts[g][s]++
                }
            }
            val probability = Array(2) { g ->
                DoubleArray(SLOTS) { s ->
                    val prior = if (inDefault(s, defaultStart, defaultEnd)) 1.0 else 0.0
                    (counts[g][s] + prior * SafetyDefaults.PRIOR_DAYS) / (days[g] + SafetyDefaults.PRIOR_DAYS)
                }
            }
            val gaps = Array(2) { Array(SLOTS) { mutableListOf<Long>() } }
            for ((date, times) in byDay) {
                val g = group(dayStart(date, zone), zone)
                val start = dayStart(date, zone)
                for (s in 0 until SLOTS) {
                    if (probability[g][s] < SafetyDefaults.ACTIVE_PROBABILITY) continue
                    val middle = start + s * SLOT_MS + SLOT_MS / 2
                    val i = times.indexOfLast { it <= middle }
                    if (i < 0 || i == times.lastIndex) continue
                    var k = s + 1
                    while (k < SLOTS && probability[g][k] >= SafetyDefaults.ACTIVE_PROBABILITY) k++
                    gaps[g][s] += minOf(times[i + 1], start + k * SLOT_MS) - times[i]
                }
            }
            val quantile = Array(2) { g ->
                Array(SLOTS) { s ->
                    val near = (s - 2..s + 2).filter { it in 0 until SLOTS }.flatMap { gaps[g][it] }
                    val pool = if (near.size >= SafetyDefaults.MIN_GAP_SAMPLES) near else gaps[g].flatMap { it }
                    if (pool.size < SafetyDefaults.MIN_GAP_SAMPLES) null else quantile(pool, SafetyDefaults.GAP_QUANTILE)
                }
            }
            return Routine(probability, quantile, days)
        }

        private fun dayStart(date: LocalDate, zone: ZoneId) = date.atStartOfDay(zone).toInstant().toEpochMilli()

        fun quantile(values: List<Long>, q: Double): Long {
            val sorted = values.sorted()
            return sorted[(ceil(q * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)]
        }
    }
}
