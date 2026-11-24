package com.yusuaois.stillalive.core.model.query

import com.yusuaois.stillalive.core.model.data.Event
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

/**
 * Selects events by type and optional payload equality:
 * `{"type": "core.reminder.fired", "where": {"pluginId": "sedentary"}}`; a type ending in `.*` matches a prefix.
 */
@Serializable
data class EventFilter(
    val type: String,
    val where: Map<String, JsonPrimitive> = emptyMap(),
) {
    init {
        require(type.isNotBlank()) { "EventFilter.type must not be blank" }
    }

    val isPrefix: Boolean get() = type.endsWith(".*")

    fun matchesType(eventType: String): Boolean =
        if (isPrefix) eventType.startsWith(type.removeSuffix("*")) else eventType == type

    fun matches(event: Event): Boolean =
        matchesType(event.type.value) && where.all { (key, expected) -> event.payload[key] == expected }

    companion object {
        fun of(type: String, vararg where: Pair<String, String>): EventFilter =
            EventFilter(type, where.associate { (k, v) -> k to JsonPrimitive(v) })
    }
}
