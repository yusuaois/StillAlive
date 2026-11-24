package com.yusuaois.stillalive.core.model.text

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class AppLanguageTest {
    private fun l(tag: String) = Locale.forLanguageTag(tag)

    @Test
    fun `supported languages, Chinese only in the simplified script`() {
        assertThat(AppLanguage.of(l("en-GB"))).isEqualTo(AppLanguage.ENGLISH)
        assertThat(AppLanguage.of(l("de-AT"))).isEqualTo(AppLanguage.GERMAN)
        assertThat(AppLanguage.of(l("zh-CN"))).isEqualTo(AppLanguage.CHINESE)
        assertThat(AppLanguage.of(l("zh-Hans-SG"))).isEqualTo(AppLanguage.CHINESE)
        assertThat(AppLanguage.of(l("zh"))).isEqualTo(AppLanguage.CHINESE)
        assertThat(AppLanguage.of(l("zh-TW"))).isNull()
        assertThat(AppLanguage.of(l("zh-Hant-CN"))).isNull()
        assertThat(AppLanguage.of(l("fr-FR"))).isNull()
    }

    @Test
    fun `the app's choice first, then the first supported system language, else English`() {
        assertThat(AppLanguage.effectiveLocale(listOf(l("de")), listOf(l("zh-CN")))).isEqualTo(l("de"))
        assertThat(AppLanguage.effectiveLocale(emptyList(), listOf(l("de-AT"), l("en-US")))).isEqualTo(l("de-AT"))
        assertThat(AppLanguage.effectiveLocale(emptyList(), listOf(l("zh-CN")))).isEqualTo(l("zh-CN"))
        assertThat(AppLanguage.effectiveLocale(emptyList(), listOf(l("fr-FR"), l("de-DE")))).isEqualTo(l("de-DE"))
        assertThat(AppLanguage.effectiveLocale(emptyList(), listOf(l("fr-FR"), l("zh-TW")))).isEqualTo(l("en-US"))
        assertThat(AppLanguage.effectiveLocale(emptyList(), emptyList())).isEqualTo(l("en-US"))
    }

    @Test
    fun `texts resolve the effective locale's language`() {
        val text = LocalizedText.of("Today", "Heute", "今天")
        assertThat(text.resolve(AppLanguage.CHINESE.tag)).isEqualTo("今天")
        assertThat(text.resolve("zh-Hans-SG")).isEqualTo("今天")
        assertThat(text.resolve("de-AT")).isEqualTo("Heute")
        assertThat(text.resolve("en-US")).isEqualTo("Today")
        assertThat(LocalizedText(mapOf("en" to "Today", "de" to "Heute")).resolve("zh-CN")).isEqualTo("Today")
        assertThat(LocalizedText.verbatim("My script").resolve("de")).isEqualTo("My script")
    }
}
