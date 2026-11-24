package com.yusuaois.stillalive.core.model.data

import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import kotlinx.serialization.Serializable

/** Catalog entry of a data stream: payload type name (e.g. `Vec3Frames`) and a human-readable rate (e.g. "50 Hz"). */
@Serializable
data class StreamDescriptor(
    val id: String,
    val displayName: LocalizedText,
    val description: LocalizedText,
    val payload: String,
    val unit: String? = null,
    val rate: String,
    val privacy: PrivacyClass,
    val owner: PluginId,
)

@Serializable
data class StateValue(val id: String, val label: LocalizedText, val colorHint: String? = null)

@Serializable
data class StateDescriptor(
    val id: StateId,
    val displayName: LocalizedText,
    val description: LocalizedText,
    val values: List<StateValue>,
    val persisted: Boolean = true,
    val owner: PluginId,
) {
    fun allows(value: String): Boolean = values.any { it.id == value }
}

@Serializable
enum class FieldType { STRING, INT, LONG, DOUBLE, BOOL, ENUM, OBJECT, STRING_LIST }

@Serializable
data class FieldSpec(
    val name: String,
    val type: FieldType,
    val unit: String? = null,
    val required: Boolean = true,
    val enumValues: List<String> = emptyList(),
    val enumLabels: Map<String, com.yusuaois.stillalive.core.model.text.LocalizedText> = emptyMap(),
)

@Serializable
data class EventDescriptor(
    val type: EventType,
    val displayName: LocalizedText,
    val description: LocalizedText,
    val fields: List<FieldSpec>,
    val owner: PluginId,
)
