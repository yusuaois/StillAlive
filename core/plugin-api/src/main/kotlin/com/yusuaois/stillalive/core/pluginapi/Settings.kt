package com.yusuaois.stillalive.core.pluginapi

import com.yusuaois.stillalive.core.model.data.DndWindow
import com.yusuaois.stillalive.core.model.text.LocalizedText
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.time.LocalTime

/**
 * Settings schema of a plugin or the core; the settings page is generated from it. Defaults come from one `*Defaults`
 * object per owner; `healthRelated` fields show "Not medical advice".
 */
@Serializable
data class SettingsSchema(val fields: List<SettingField> = emptyList()) {
    init {
        require(fields.map { it.key }.toSet().size == fields.size) { "Duplicate setting keys" }
    }

    fun field(key: String): SettingField? = fields.firstOrNull { it.key == key }

    /** All defaults as stored values. */
    fun defaults(): Map<String, JsonPrimitive> = fields.associate { it.key to it.defaultValue }
}

@Serializable
sealed interface SettingField {
    val key: String
    val label: LocalizedText
    val help: LocalizedText?
    val healthRelated: Boolean
    val defaultValue: JsonPrimitive

    /** Returns the value if valid, otherwise null. */
    fun validate(value: JsonPrimitive): JsonPrimitive?

    @Serializable @SerialName("int")
    data class IntField(
        override val key: String, override val label: LocalizedText, override val help: LocalizedText? = null,
        val default: Int, val min: Int, val max: Int, val step: Int = 1, val unit: String? = null,
        override val healthRelated: Boolean = false,
    ) : SettingField {
        init { require(default in min..max) { "Default of $key outside $min..$max" } }
        override val defaultValue get() = JsonPrimitive(default)
        override fun validate(value: JsonPrimitive) = value.intOrNull?.takeIf { it in min..max }?.let(::JsonPrimitive)
    }

    @Serializable @SerialName("bool")
    data class BoolField(
        override val key: String, override val label: LocalizedText, override val help: LocalizedText? = null,
        val default: Boolean, override val healthRelated: Boolean = false,
    ) : SettingField {
        override val defaultValue get() = JsonPrimitive(default)
        override fun validate(value: JsonPrimitive) = value.booleanOrNull?.let(::JsonPrimitive)
    }

    @Serializable @SerialName("enum")
    data class EnumField(
        override val key: String, override val label: LocalizedText, override val help: LocalizedText? = null,
        val default: String, val options: List<EnumOption>, override val healthRelated: Boolean = false,
    ) : SettingField {
        init { require(options.any { it.id == default }) { "Default of $key is not an option" } }
        override val defaultValue get() = JsonPrimitive(default)
        override fun validate(value: JsonPrimitive) = value.content.takeIf { v -> options.any { it.id == v } }?.let(::JsonPrimitive)
    }

    /** Local time of day "HH:mm". */
    @Serializable @SerialName("time_of_day")
    data class TimeOfDayField(
        override val key: String, override val label: LocalizedText, override val help: LocalizedText? = null,
        val default: String, override val healthRelated: Boolean = false,
    ) : SettingField {
        init { LocalTime.parse(default) }
        override val defaultValue get() = JsonPrimitive(default)
        override fun validate(value: JsonPrimitive) = runCatching { LocalTime.parse(value.content) }.getOrNull()?.let { value }
    }

    /** A decimal number, e.g. the hydration large-deficit factor 2.0 (1.5–4.0). */
    @Serializable @SerialName("decimal")
    data class DecimalField(
        override val key: String, override val label: LocalizedText, override val help: LocalizedText? = null,
        val default: Double, val min: Double, val max: Double, val step: Double = 0.1, val unit: String? = null,
        override val healthRelated: Boolean = false,
    ) : SettingField {
        init { require(default in min..max) { "Default of $key outside $min..$max" } }
        override val defaultValue get() = JsonPrimitive(default)
        override fun validate(value: JsonPrimitive) = value.doubleOrNull?.takeIf { it in min..max }?.let(::JsonPrimitive)
    }

    /** Duration in milliseconds; [displayUnit] is how the settings page shows it (s, min, h). */
    @Serializable @SerialName("duration")
    data class DurationField(
        override val key: String, override val label: LocalizedText, override val help: LocalizedText? = null,
        val defaultMs: Long, val minMs: Long, val maxMs: Long, val displayUnit: String = "min",
        override val healthRelated: Boolean = false,
    ) : SettingField {
        init { require(defaultMs in minMs..maxMs) { "Default of $key outside range" } }
        override val defaultValue get() = JsonPrimitive(defaultMs)
        override fun validate(value: JsonPrimitive) = value.longOrNull?.takeIf { it in minMs..maxMs }?.let(::JsonPrimitive)
    }

    /**
     * Free text, e.g. the export broker's host or a department. [pattern] (a regex for the whole value) and
     * [maxLength] validate it; a [secret] (an access token) is shown hidden on the settings page.
     */
    @Serializable @SerialName("text")
    data class TextField(
        override val key: String, override val label: LocalizedText, override val help: LocalizedText? = null,
        val default: String, val maxLength: Int = 64, val pattern: String? = null, val secret: Boolean = false,
        override val healthRelated: Boolean = false,
    ) : SettingField {
        init { require(validText(default)) { "Default of $key is not valid" } }
        override val defaultValue get() = JsonPrimitive(default)
        override fun validate(value: JsonPrimitive) = value.takeIf { it.isString && validText(it.content) }

        private fun validText(text: String) = text.length <= maxLength && (pattern == null || Regex(pattern).matches(text))
    }

    /**
     * A list of named, weekday-dependent time windows (Do-Not-Disturb), stored as the JSON text of
     * `List<DndWindow>`; an empty list is valid.
     */
    @Serializable @SerialName("time_windows")
    data class TimeWindowsField(
        override val key: String, override val label: LocalizedText, override val help: LocalizedText? = null,
        val default: List<DndWindow>, override val healthRelated: Boolean = false,
    ) : SettingField {
        init { require(default.size <= DndWindow.MAX_WINDOWS) { "Too many default windows for $key" } }
        override val defaultValue get() = JsonPrimitive(DndWindow.encode(default))
        override fun validate(value: JsonPrimitive) =
            value.takeIf { it.isString }?.let { DndWindow.decode(it.content) }?.let { JsonPrimitive(DndWindow.encode(it)) }
    }
}

@Serializable
data class EnumOption(val id: String, val label: LocalizedText)

/** Current settings of one owner, with typed access (falls back to the schema default). */
data class SettingsValues(val schema: SettingsSchema, val values: Map<String, JsonPrimitive>) {
    private fun raw(key: String): JsonPrimitive =
        values[key] ?: schema.field(key)?.defaultValue ?: throw IllegalArgumentException("Unknown setting '$key'")

    fun int(key: String): Int = raw(key).intOrNull ?: error("Setting $key is not an int")
    fun long(key: String): Long = raw(key).longOrNull ?: error("Setting $key is not a long")
    fun double(key: String): Double = raw(key).doubleOrNull ?: error("Setting $key is not a number")
    fun bool(key: String): Boolean = raw(key).booleanOrNull ?: error("Setting $key is not a boolean")
    fun string(key: String): String = raw(key).content
    fun time(key: String): LocalTime = LocalTime.parse(raw(key).content)
    fun windows(key: String): List<DndWindow> = DndWindow.decode(raw(key).content) ?: emptyList()
}

interface PluginSettings {
    val values: StateFlow<SettingsValues>
}
