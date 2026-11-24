package com.yusuaois.stillalive.core.model.text

import java.util.Locale

/**
 * The UI languages: Simplified Chinese, English and German; any other language, Traditional Chinese included, falls
 * back to English. [code] is the key in [LocalizedText]; [tag] is the locale the app sets for the language.
 */
enum class AppLanguage(val code: String, val tag: String) {
    CHINESE(LocalizedText.CHINESE, "zh-CN"),
    ENGLISH(LocalizedText.ENGLISH, "en-US"),
    GERMAN(LocalizedText.GERMAN, "de"),
    ;

    val locale: Locale get() = Locale.forLanguageTag(tag)

    companion object {
        val DEFAULT = ENGLISH

        /** The supported language of [locale], or null. Chinese counts only in the simplified script. */
        fun of(locale: Locale): AppLanguage? = when (locale.language) {
            LocalizedText.ENGLISH -> ENGLISH
            LocalizedText.GERMAN -> GERMAN
            LocalizedText.CHINESE -> if (isSimplified(locale)) CHINESE else null
            else -> null
        }

        /**
         * The locale the whole UI uses — texts, dates, numbers and units: the first supported locale of the app's own
         * choice (the per-app language), else the first supported one of the system's list, else English. A
         * supported locale is kept with its region (`de-AT` stays Austrian German); only the language must match.
         */
        fun effectiveLocale(appLocales: List<Locale>, systemLocales: List<Locale>): Locale =
            appLocales.firstOrNull { of(it) != null }
                ?: systemLocales.firstOrNull { of(it) != null }
                ?: DEFAULT.locale

        /** Chinese script: explicit (`zh-Hans`, `zh-Hant`), else implied by the region as Android does (TW, HK, MO). */
        private fun isSimplified(locale: Locale): Boolean = when (locale.script) {
            "Hans" -> true
            "" -> locale.country !in TRADITIONAL_REGIONS
            else -> false
        }

        private val TRADITIONAL_REGIONS = setOf("TW", "HK", "MO")
    }
}
