package com.yusuaois.stillalive.core.platform.locale

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi
import com.yusuaois.stillalive.core.model.text.AppLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * The app's effective UI locale: the user's choice (stored in [LocaleManager] on API 33+, else in preferences), else
 * the first supported system language, else English. Activities use [wrap]; non-activity code uses [localized].
 */
object AppLocales {
    private const val PREFS = "app_language"
    private const val KEY_TAG = "tag"

    private val current = MutableStateFlow<Locale>(AppLanguage.DEFAULT.locale)
    val locale: StateFlow<Locale> = current.asStateFlow()

    @Volatile private var cache: Pair<Locale, Context>? = null

    /** The language the user picked, or null for "follow the system". */
    fun chosen(context: Context): AppLanguage? = appLocales(context).firstNotNullOfOrNull { AppLanguage.of(it) }

    /** Picks [language] (null = follow the system) and makes it the effective locale. */
    fun choose(context: Context, language: AppLanguage?) {
        if (Build.VERSION.SDK_INT >= 33) {
            setPlatformLocales(context, language)
        } else {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            if (language == null) prefs.remove(KEY_TAG) else prefs.putString(KEY_TAG, language.tag)
            prefs.commit()
        }
        refresh(context)
    }

    /** Recomputes the effective locale and makes it the process default (formatters without an explicit locale). */
    fun refresh(context: Context): Locale {
        val effective = AppLanguage.effectiveLocale(appLocales(context), systemLocales(context))
        if (Locale.getDefault() != effective) LocaleList.setDefault(LocaleList(effective))
        current.value = effective
        return effective
    }

    /** For `attachBaseContext` of an activity: the base context with the effective locale. */
    fun wrap(base: Context): Context {
        val effective = refresh(base)
        return base.createConfigurationContext(localeOnly(effective))
    }

    /** [context] with the effective locale — strings for notifications and spoken cues. Cached per locale. */
    fun localized(context: Context): Context {
        val effective = current.value
        cache?.let { (locale, ctx) -> if (locale == effective) return ctx }
        return context.applicationContext.createConfigurationContext(localeOnly(effective)).also { cache = effective to it }
    }

    val languageTag: String get() = current.value.toLanguageTag()

    /** An override that changes nothing but the locale (every other field stays undefined). */
    private fun localeOnly(locale: Locale) = Configuration().apply { setLocale(locale) }

    private fun appLocales(context: Context): List<Locale> =
        if (Build.VERSION.SDK_INT >= 33) {
            platformAppLocales(context)
        } else {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TAG, null)
                ?.let { listOf(Locale.forLanguageTag(it)) }.orEmpty()
        }

    private fun systemLocales(context: Context): List<Locale> =
        (if (Build.VERSION.SDK_INT >= 33) platformSystemLocales(context) else Resources.getSystem().configuration.locales).toList()

    @RequiresApi(33)
    private fun platformAppLocales(context: Context): List<Locale> =
        context.getSystemService(LocaleManager::class.java)?.applicationLocales?.toList().orEmpty()

    @RequiresApi(33)
    private fun platformSystemLocales(context: Context): LocaleList =
        context.getSystemService(LocaleManager::class.java)?.systemLocales ?: Resources.getSystem().configuration.locales

    @RequiresApi(33)
    private fun setPlatformLocales(context: Context, language: AppLanguage?) {
        context.getSystemService(LocaleManager::class.java)?.applicationLocales =
            language?.let { LocaleList.forLanguageTags(it.tag) } ?: LocaleList.getEmptyLocaleList()
    }

    private fun LocaleList.toList(): List<Locale> = (0 until size()).map { get(it) }
}
