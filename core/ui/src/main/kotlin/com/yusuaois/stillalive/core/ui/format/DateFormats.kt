package com.yusuaois.stillalive.core.ui.format

import com.yusuaois.stillalive.core.model.text.AppLanguage
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Date patterns per UI language, so that weekdays and months always match the app language. Clock times use the
 * 24-hour `HH:mm` in every language.
 */
object DateFormats {

    /** Day header of the daily review, e.g. `Tue, 24 Nov 2026` in English; year-month-day then weekday in Chinese. */
    fun dayHeader(locale: Locale): DateTimeFormatter = pattern(locale, en = "EEE, d MMM yyyy", de = "EEE, d. MMM yyyy", zh = "yyyy年M月d日 EEE")

    /** A day in a list of days, e.g. `Tue 24 Nov` in English; month-day then weekday in Chinese. */
    fun shortDay(locale: Locale): DateTimeFormatter = pattern(locale, en = "EEE d MMM", de = "EEE d.M.", zh = "M月d日 EEE")

    /** A moment within the last week: localized weekday and `HH:mm`, e.g. `Tue 14:30`. */
    fun weekdayTime(locale: Locale): DateTimeFormatter = pattern(locale, en = "EEE HH:mm", de = "EEE HH:mm", zh = "EEE HH:mm")

    /** The localized short weekday alone (chart axes), e.g. `Tue`. */
    fun weekday(locale: Locale): DateTimeFormatter = pattern(locale, en = "EEE", de = "EEE", zh = "EEE")

    /** A date in the locale's own medium style, e.g. `Nov 24, 2026` in English or `24.11.2026` in German. */
    fun mediumDate(locale: Locale): DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)

    private fun pattern(locale: Locale, en: String, de: String, zh: String): DateTimeFormatter =
        DateTimeFormatter.ofPattern(
            when (AppLanguage.of(locale)) {
                AppLanguage.GERMAN -> de
                AppLanguage.CHINESE -> zh
                AppLanguage.ENGLISH, null -> en
            },
            locale,
        )
}
