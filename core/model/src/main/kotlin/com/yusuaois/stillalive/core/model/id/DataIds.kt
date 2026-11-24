package com.yusuaois.stillalive.core.model.id

import kotlinx.serialization.Serializable

/** Grammar and namespaces of data IDs: `<namespace>.<name>`, lowercase segments; scripts own `user.<scriptId>`. */
object DataIds {
    private val ID = Regex("""^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$""")
    private val PLUGIN_ID = Regex("""^[a-z][a-z0-9_]*$""")
    const val MAX_LENGTH = 96

    const val CORE = "core"
    const val USER = "user"

    val RESERVED_PLUGIN_IDS: Set<String> = setOf("core", "user", "sys", "app", "test")

    fun isValid(id: String): Boolean = id.length <= MAX_LENGTH && ID.matches(id)

    fun requireValid(id: String) {
        require(isValid(id)) { "Invalid data ID '$id': expected <namespace>.<name>, lowercase segments [a-z][a-z0-9_]*" }
    }

    fun isValidPluginId(id: String): Boolean = PLUGIN_ID.matches(id) && id.length <= 32

    /** `sedentary.sitting_time` → `sedentary`; `user.focus.score` → `user.focus` (scripts own `user.<scriptId>`). */
    fun namespaceOf(id: String): String {
        val parts = id.split('.')
        return if (parts[0] == USER && parts.size >= 3) "${parts[0]}.${parts[1]}" else parts[0]
    }

    /** True if [id] lies in [namespace] (`core`, a plugin ID, or `user.<scriptId>`). */
    fun belongsTo(id: String, namespace: String): Boolean = namespaceOf(id) == namespace
}

@JvmInline
@Serializable
value class MetricId(val value: String) {
    init { DataIds.requireValid(value) }
    override fun toString(): String = value
}

@JvmInline
@Serializable
value class StateId(val value: String) {
    init { DataIds.requireValid(value) }
    override fun toString(): String = value
}

@JvmInline
@Serializable
value class EventType(val value: String) {
    init { DataIds.requireValid(value) }
    override fun toString(): String = value
}

/** Plugin ID = namespace of everything the plugin publishes; scripts use `user.<scriptId>`. */
@JvmInline
@Serializable
value class PluginId(val value: String) {
    init {
        require(DataIds.isValidPluginId(value) || (value.startsWith("user.") && DataIds.isValid(value))) {
            "Invalid plugin ID '$value'"
        }
    }
    override fun toString(): String = value

    companion object {
        val CORE = PluginId(DataIds.CORE)
    }
}

/** A typed live stream (L0–L2), e.g. `StreamId<PostureSnapshot>("core.activity.posture")`. */
data class StreamId<T : Any>(val value: String) {
    init { DataIds.requireValid(value) }
    override fun toString(): String = value
}
