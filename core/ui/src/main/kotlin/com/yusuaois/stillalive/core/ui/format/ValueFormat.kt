package com.yusuaois.stillalive.core.ui.format

import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.text.AppLanguage
import com.yusuaois.stillalive.core.model.widget.DisplayUnits
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Pure formatting of canonical-unit values for display in the given [Locale]. Durations are truncated to the completed
 * display unit (29 min 59 s is "29 min"); other quantities are rounded. Chinese uses unit words without a space.
 */
object ValueFormat {
    private val time = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    /** Automatic formatting of a value in its canonical [unit]. */
    fun format(value: Double?, unit: String, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        if (value == null || value.isNaN()) return "–"
        return when (unit) {
            Units.MILLISECOND -> duration(value.roundToLong(), locale)
            Units.SECOND -> duration((value * 1_000).roundToLong(), locale)
            Units.RATIO -> percent(String.format(locale, "%.0f", value * 100), locale)
            Units.MILLILITRE -> withUnit(String.format(locale, "%,d", value.roundToLong()), "ml", locale)
            Units.COUNT, Units.STEPS -> String.format(locale, "%,d", value.roundToLong())
            Units.EPOCH_MILLISECOND -> if (value <= 0) "–" else clockTime(value.roundToLong(), zone)
            Units.DIMENSIONLESS -> if (abs(value - value.roundToLong()) < 1e-9) String.format(locale, "%,d", value.roundToLong()) else String.format(locale, "%.2f", value)
            else -> withUnit(String.format(locale, "%.2f", value), unit, locale)
        }
    }

    /** A value in the canonical [unit] shown in the widget's display unit; `null` display = [format]. */
    fun formatIn(value: Double?, unit: String, display: String?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        if (value == null || value.isNaN()) return "–"
        if (display == null) return format(value, unit, zone, locale)
        val raw = DisplayUnits.toDisplay(value, unit, display)
        val isDuration = unit == Units.MILLISECOND || unit == Units.SECOND
        val v = if (isDuration && display != "h") truncate(raw, 0) else raw
        return when (display) {
            "h" -> {
                val h = if (isDuration) truncate(v, if (abs(v) < 10) 1 else 0) else v
                withUnit(String.format(locale, if (abs(h) < 10 && abs(h - Math.round(h)) >= 0.05) "%.1f" else "%.0f", h), "h", locale)
            }
            "l" -> withUnit(String.format(locale, "%.2f", v), "l", locale)
            "%" -> percent(String.format(locale, "%.0f", v), locale)
            "ratio" -> String.format(locale, "%.2f", v)
            "count", "steps" -> String.format(locale, "%,d", v.roundToLong())
            else -> withUnit(String.format(locale, "%,d", v.roundToLong()), display, locale)
        }
    }

    /** A difference with an explicit sign: `+12 min`, `−250 ml`, `±0 min`. */
    fun signed(delta: Double, unit: String, display: String?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val magnitude = formatIn(abs(delta), unit, display, zone, locale)
        return when {
            delta > 0 -> "+$magnitude"
            delta < 0 -> "−$magnitude"
            else -> "±$magnitude"
        }
    }

    /** Truncates towards zero to [decimals] places (tolerant of floating-point noise just below a boundary). */
    private fun truncate(v: Double, decimals: Int): Double {
        val f = 10.0.pow(decimals)
        val scaled = v * f
        val t = if (scaled >= 0) floor(scaled + 1e-9) else -floor(-scaled + 1e-9)
        return t / f
    }

    fun clockTime(epochMs: Long, zone: ZoneId): String = Instant.ofEpochMilli(epochMs).atZone(zone).format(time)

    /**
     * Formats [ms] as `45 min`, `1 h 05 min` or `40 s` (Chinese: unit words, no spaces), truncated to completed units;
     * negative durations keep their sign.
     */
    fun duration(ms: Long, locale: Locale = Locale.getDefault()): String {
        val sign = if (ms < 0) "−" else ""
        val total = abs(ms)
        val minutes = total / 60_000
        if (AppLanguage.of(locale) == AppLanguage.CHINESE) {
            return sign + when {
                total < 60_000 -> "${total / 1_000}秒"
                minutes < 60 -> "${minutes}分钟"
                minutes % 60 == 0L -> "${minutes / 60}小时"
                else -> "${minutes / 60}小时${minutes % 60}分钟"
            }
        }
        return when {
            total < 60_000 -> "$sign${total / 1_000} s"
            minutes < 60 -> "$sign$minutes min"
            else -> String.format(Locale.ROOT, "%s%d h %02d min", sign, minutes / 60, minutes % 60)
        }
    }

    /**
     * The label of [unit] in the language of [locale]: SI symbols in English and German (only "steps" is translated),
     * unit words in Chinese. Unknown units (a script's own) stay as they are.
     */
    fun unitLabel(unit: String, locale: Locale): String = UNIT_LABELS[AppLanguage.of(locale) ?: AppLanguage.DEFAULT]?.get(unit) ?: unit

    /** [number] followed by its unit: with a space for symbols, without one for Chinese unit words. */
    fun withUnit(number: String, unit: String, locale: Locale): String {
        val label = unitLabel(unit, locale)
        return when {
            label.isEmpty() -> number
            unit == "%" -> percent(number, locale)
            label.first().isCjk() -> number + label
            else -> "$number $label"
        }
    }

    /** `42 %` in English and German, `42%` in Chinese. */
    private fun percent(number: String, locale: Locale): String =
        if (AppLanguage.of(locale) == AppLanguage.CHINESE) "$number%" else "$number %"

    private fun Char.isCjk(): Boolean = Character.UnicodeScript.of(code) == Character.UnicodeScript.HAN

    private val UNIT_LABELS: Map<AppLanguage, Map<String, String>> = mapOf(
        AppLanguage.ENGLISH to mapOf("steps" to "steps"),
        AppLanguage.GERMAN to mapOf("steps" to "Schritte"),
        AppLanguage.CHINESE to mapOf(
            "s" to "秒", "min" to "分钟", "h" to "小时", "d" to "天", "ml" to "毫升", "l" to "升", "steps" to "步", "count" to "次",
        ),
    )

    /** A value in the canonical [unit] expressed in a display unit (`min`, `h`, `s`, `%`) — for axes and goals. */
    fun convert(value: Double, unit: String, displayUnit: String?): Double = DisplayUnits.toDisplay(value, unit, displayUnit)

    /** The display unit an axis uses when the widget names none: hours for long durations, % for ratios. */
    fun axisUnit(unit: String, maxCanonical: Double): String? = when (unit) {
        Units.MILLISECOND -> when {
            maxCanonical >= 2 * 3_600_000.0 -> "h"
            maxCanonical >= 2 * 60_000.0 -> "min"
            else -> "s"
        }
        Units.SECOND -> if (maxCanonical >= 2 * 3_600.0) "h" else "min"
        Units.RATIO -> "%"
        Units.MILLILITRE -> if (maxCanonical >= 5_000) "l" else "ml"
        else -> null
    }

    /**
     * A "nice" axis maximum for two equal intervals (0, max/2, max): the half step is rounded up to 1, 1.5, 2, 2.5,
     * 3, 4, 5, 6 or 8 × 10ⁿ.
     */
    fun niceAxisMax(maxValue: Double): Double {
        if (maxValue <= 0 || maxValue.isNaN()) return 1.0
        val half = maxValue / 2
        val exponent = floor(log10(half))
        val base = 10.0.pow(exponent)
        val fraction = half / base
        val nice = listOf(1.0, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 8.0, 10.0).first { fraction <= it + 1e-9 }
        return nice * base * 2
    }

    /** Tick label without unit: whole numbers where possible. */
    fun tick(value: Double, locale: Locale = Locale.getDefault()): String =
        if (abs(value - value.roundToLong()) < 1e-9) String.format(locale, "%,d", value.roundToLong())
        else String.format(locale, "%.1f", value)

    /** Rounds up to whole hours in [zone] (axes of timelines). */
    fun ceilHour(epochMs: Long, zone: ZoneId): Long {
        val t = Instant.ofEpochMilli(epochMs).atZone(zone)
        val floor = t.withMinute(0).withSecond(0).withNano(0)
        return (if (floor.toInstant().toEpochMilli() == epochMs) floor else floor.plusHours(1)).toInstant().toEpochMilli()
    }

    fun floorHour(epochMs: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(epochMs).atZone(zone).withMinute(0).withSecond(0).withNano(0).toInstant().toEpochMilli()

    /** Label every n-th of [count] slots so that labels of [labelWidth] do not collide on [width]. */
    fun labelEvery(count: Int, labelWidth: Float, width: Float): Int =
        if (count <= 0 || width <= 0f) 1 else maxOf(1, ceil(labelWidth * 1.4f * count / width).toInt())
}
