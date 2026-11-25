package com.yusuaois.stillalive.core.ui.format

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

class ValueFormatTest {
    private val zone = ZoneId.of("Europe/Berlin")

    @Test
    fun `durations, ratios, volumes, counts and timestamps`() {
        assertThat(ValueFormat.format(2_700_000.0, "ms", zone, Locale.ENGLISH)).isEqualTo("45 min")
        assertThat(ValueFormat.format(3_900_000.0, "ms", zone, Locale.ENGLISH)).isEqualTo("1 h 05 min")
        assertThat(ValueFormat.format(40_000.0, "ms", zone, Locale.ENGLISH)).isEqualTo("40 s")
        assertThat(ValueFormat.format(0.827, "ratio", zone, Locale.ENGLISH)).isEqualTo("83 %")
        assertThat(ValueFormat.format(2180.4, "ml", zone, Locale.ENGLISH)).isEqualTo("2,180 ml")
        assertThat(ValueFormat.format(2180.4, "ml", zone, Locale.GERMAN)).isEqualTo("2.180 ml")
        assertThat(ValueFormat.format(3.0, "count", zone, Locale.ENGLISH)).isEqualTo("3")
        val nine = LocalDateTime.parse("2026-11-21T09:00").atZone(zone).toInstant().toEpochMilli()
        assertThat(ValueFormat.format(nine.toDouble(), "epoch_ms", zone)).isEqualTo("09:00")
        assertThat(ValueFormat.format(0.0, "epoch_ms", zone)).isEqualTo("–")
        assertThat(ValueFormat.format(null, "ms", zone)).isEqualTo("–")
        assertThat(ValueFormat.format(100.0, "1", zone, Locale.ENGLISH)).isEqualTo("100")
        assertThat(ValueFormat.format(0.375, "1", zone, Locale.ENGLISH)).isEqualTo("0.38")
        assertThat(ValueFormat.duration(-120_000)).isEqualTo("−2 min")
    }

    @Test
    fun `units follow the app language`() {
        val zh = Locale.forLanguageTag("zh-CN")
        assertThat(ValueFormat.duration(2_700_000, zh)).isEqualTo("45分钟")
        assertThat(ValueFormat.duration(3_900_000, zh)).isEqualTo("1小时5分钟")
        assertThat(ValueFormat.duration(7_200_000, zh)).isEqualTo("2小时")
        assertThat(ValueFormat.duration(40_000, zh)).isEqualTo("40秒")
        assertThat(ValueFormat.duration(-120_000, zh)).isEqualTo("−2分钟")
        assertThat(ValueFormat.format(2180.4, "ml", zone, zh)).isEqualTo("2,180毫升")
        assertThat(ValueFormat.format(0.827, "ratio", zone, zh)).isEqualTo("83%")
        assertThat(ValueFormat.formatIn(5_400_000.0, "ms", "h", zone, zh)).isEqualTo("1.5小时")
        assertThat(ValueFormat.formatIn(1_250.0, "ml", "l", zone, zh)).isEqualTo("1.25升")
        assertThat(ValueFormat.signed(720_000.0, "ms", null, zone, zh)).isEqualTo("+12分钟")
        assertThat(ValueFormat.duration(3_900_000, Locale.GERMAN)).isEqualTo("1 h 05 min")
        assertThat(ValueFormat.withUnit("40", "steps", Locale.GERMAN)).isEqualTo("40 Schritte")
        assertThat(ValueFormat.withUnit("40", "steps", zh)).isEqualTo("40步")
        assertThat(ValueFormat.withUnit("40", "steps", Locale.ENGLISH)).isEqualTo("40 steps")
        assertThat(ValueFormat.withUnit("50", "%", zh)).isEqualTo("50%")
        assertThat(ValueFormat.unitLabel("m/s²", zh)).isEqualTo("m/s²")
        assertThat(ValueFormat.duration(2_700_000, Locale.FRANCE)).isEqualTo("45 min")
    }

    @Test
    fun `dates follow the app language`() {
        val day = java.time.LocalDate.parse("2026-11-24")
        val zh = Locale.forLanguageTag("zh-CN")
        assertThat(day.format(DateFormats.dayHeader(Locale.ENGLISH))).isEqualTo("Tue, 24 Nov 2026")
        assertThat(day.format(DateFormats.dayHeader(zh))).isEqualTo("2026年11月24日 周二")
        assertThat(day.format(DateFormats.shortDay(Locale.GERMAN))).isEqualTo("Di. 24.11.")
        assertThat(day.format(DateFormats.shortDay(zh))).isEqualTo("11月24日 周二")
        assertThat(day.format(DateFormats.weekday(zh))).isEqualTo("周二")
        assertThat(day.atTime(14, 30).format(DateFormats.weekdayTime(zh))).isEqualTo("周二 14:30")
        assertThat(day.format(DateFormats.mediumDate(zh))).isEqualTo("2026年11月24日")
    }

    @Test
    fun `conversion to display units`() {
        assertThat(ValueFormat.convert(5_400_000.0, "ms", "h")).isEqualTo(1.5)
        assertThat(ValueFormat.convert(2_700_000.0, "ms", "min")).isEqualTo(45.0)
        assertThat(ValueFormat.convert(0.5, "ratio", "%")).isEqualTo(50.0)
        assertThat(ValueFormat.convert(250.0, "ml", "ml")).isEqualTo(250.0)
    }

    @Test
    fun `display units, signed deltas and axes`() {
        assertThat(ValueFormat.formatIn(5_400_000.0, "ms", "h", zone, Locale.ENGLISH)).isEqualTo("1.5 h")
        assertThat(ValueFormat.formatIn(5_400_000.0, "ms", "h", zone, Locale.GERMAN)).isEqualTo("1,5 h")
        assertThat(ValueFormat.formatIn(2_730_000.0, "ms", "min", zone, Locale.ENGLISH)).isEqualTo("45 min")
        assertThat(ValueFormat.formatIn(1_799_000.0, "ms", "min", zone, Locale.ENGLISH)).isEqualTo(ValueFormat.duration(1_799_000))
        assertThat(ValueFormat.duration(1_799_000)).isEqualTo("29 min")
        assertThat(ValueFormat.formatIn(5_390_000.0, "ms", "h", zone, Locale.ENGLISH)).isEqualTo("1.4 h")
        assertThat(ValueFormat.formatIn(39_999_000.0, "ms", "h", zone, Locale.ENGLISH)).isEqualTo("11 h")
        assertThat(ValueFormat.formatIn(59.9, "s", "s", zone, Locale.ENGLISH)).isEqualTo("59 s")
        assertThat(ValueFormat.formatIn(249.6, "ml", "ml", zone, Locale.ENGLISH)).isEqualTo("250 ml")
        assertThat(ValueFormat.formatIn(0.42, "ratio", "%", zone, Locale.ENGLISH)).isEqualTo("42 %")
        assertThat(ValueFormat.formatIn(1_250.0, "ml", "l", zone, Locale.ENGLISH)).isEqualTo("1.25 l")
        assertThat(ValueFormat.formatIn(2_700_000.0, "ms", null, zone, Locale.ENGLISH)).isEqualTo("45 min")
        assertThat(ValueFormat.signed(720_000.0, "ms", null, zone, Locale.ENGLISH)).isEqualTo("+12 min")
        assertThat(ValueFormat.signed(-250.0, "ml", null, zone, Locale.ENGLISH)).isEqualTo("−250 ml")
        assertThat(ValueFormat.signed(0.0, "ms", "min", zone, Locale.ENGLISH)).isEqualTo("±0 min")

        assertThat(ValueFormat.niceAxisMax(37.0)).isEqualTo(40.0)
        assertThat(ValueFormat.niceAxisMax(5.3)).isEqualTo(6.0)
        assertThat(ValueFormat.niceAxisMax(2_180.0)).isEqualTo(3_000.0)
        assertThat(ValueFormat.niceAxisMax(0.0)).isEqualTo(1.0)
        assertThat(ValueFormat.axisUnit("ms", 3 * 3_600_000.0)).isEqualTo("h")
        assertThat(ValueFormat.axisUnit("ms", 30 * 60_000.0)).isEqualTo("min")
        assertThat(ValueFormat.axisUnit("ratio", 0.5)).isEqualTo("%")
        assertThat(ValueFormat.tick(20.0, Locale.ENGLISH)).isEqualTo("20")
        assertThat(ValueFormat.tick(1.5, Locale.ENGLISH)).isEqualTo("1.5")

        val nineThirty = LocalDateTime.parse("2026-11-21T09:30").atZone(zone).toInstant().toEpochMilli()
        val nine = LocalDateTime.parse("2026-11-21T09:00").atZone(zone).toInstant().toEpochMilli()
        assertThat(ValueFormat.floorHour(nineThirty, zone)).isEqualTo(nine)
        assertThat(ValueFormat.ceilHour(nineThirty, zone)).isEqualTo(nine + 3_600_000)
        assertThat(ValueFormat.ceilHour(nine, zone)).isEqualTo(nine)
        assertThat(ValueFormat.labelEvery(24, 20f, 300f)).isEqualTo(3)
    }
}
