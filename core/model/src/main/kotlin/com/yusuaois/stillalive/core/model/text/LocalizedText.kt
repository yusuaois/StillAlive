package com.yusuaois.stillalive.core.model.text

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * Text in several languages, JSON `{"en": …, "de": …}`; a plain JSON string is shorthand for `{"en": …}`.
 * English is mandatory; built-in texts also carry `de` and `zh`.
 */
@Serializable(with = LocalizedTextSerializer::class)
data class LocalizedText(val values: Map<String, String>) {
    init {
        require(values[ENGLISH]?.isNotBlank() == true) { "LocalizedText needs an English text: $values" }
    }

    /** Resolution: exact tag → language → English. */
    fun resolve(languageTag: String): String {
        values[languageTag]?.let { return it }
        val language = languageTag.substringBefore('-').substringBefore('_').lowercase()
        return values[language] ?: values.getValue(ENGLISH)
    }

    val english: String get() = values.getValue(ENGLISH)

    override fun toString(): String = english

    companion object {
        const val ENGLISH = "en"
        const val GERMAN = "de"
        const val CHINESE = "zh"

        val LANGUAGES: List<String> = listOf(ENGLISH, GERMAN, CHINESE)

        /** A built-in text in every UI language. */
        fun of(en: String, de: String, zh: String): LocalizedText = LocalizedText(mapOf(ENGLISH to en, GERMAN to de, CHINESE to zh))

        /**
         * Text that is not ours to translate (script strings, user input, an SMS for the contact), shown as written in
         * every language. App code may use it only in the files the forbidden-API allowlist names.
         */
        fun verbatim(text: String): LocalizedText = LocalizedText(mapOf(ENGLISH to text))
    }
}

object LocalizedTextSerializer : KSerializer<LocalizedText> {
    override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

    override fun serialize(encoder: Encoder, value: LocalizedText) {
        val json = encoder as? JsonEncoder ?: error("LocalizedText can only be written as JSON")
        json.encodeJsonElement(JsonObject(value.values.mapValues { JsonPrimitive(it.value) }))
    }

    override fun deserialize(decoder: Decoder): LocalizedText {
        val json = decoder as? JsonDecoder ?: error("LocalizedText can only be read from JSON")
        return when (val element = json.decodeJsonElement()) {
            is JsonPrimitive -> LocalizedText.verbatim(element.content)
            is JsonObject -> LocalizedText(element.mapValues { it.value.jsonPrimitive.content })
            else -> throw IllegalArgumentException("LocalizedText must be a string or an object, was $element")
        }
    }
}
