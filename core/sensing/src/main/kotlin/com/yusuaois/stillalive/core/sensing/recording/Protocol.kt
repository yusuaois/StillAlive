package com.yusuaois.stillalive.core.sensing.recording

import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.text.LocalizedText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A protocol for guided recording: steps with activity and phone-location labels, duration and instruction, used for
 * the pocket protocol and short calibrations. [transitionSeconds] around label changes are marked `transition`.
 */
@Serializable
data class RecordingProtocol(
    val format: String = FORMAT,
    val id: String,
    val version: Int = 1,
    val name: LocalizedText,
    val description: LocalizedText? = null,
    val transitionSeconds: Int = 3,
    val steps: List<ProtocolStep>,
) {
    init {
        require(format == FORMAT) { "Unknown protocol format '$format' (expected $FORMAT)" }
        require(ID.matches(id)) { "Protocol id '$id' must match ${ID.pattern}" }
        require(steps.isNotEmpty()) { "Protocol $id has no steps" }
        require(transitionSeconds in 0..10) { "transitionSeconds must be 0…10" }
        val duplicate = steps.groupBy { it.id }.filterValues { it.size > 1 }.keys
        require(duplicate.isEmpty()) { "Duplicate step ids: $duplicate" }
    }

    val totalSeconds: Int get() = steps.sumOf { it.seconds + it.prepareSeconds }

    companion object {
        const val FORMAT = "stillalive.protocol/1"
        private val ID = Regex("[a-z][a-z0-9_]{0,47}")
        private val json = Json { ignoreUnknownKeys = false }

        /** Parses and validates; throws [IllegalArgumentException] with a readable message. */
        fun parse(text: String): RecordingProtocol = try {
            json.decodeFromString(serializer(), text)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException(e.message?.lineSequence()?.firstOrNull() ?: "Invalid protocol", e)
        }
    }
}

/**
 * One protocol step: [activity] label (null = unlabelled), labelled [seconds] after an unlabelled [prepareSeconds]
 * lead-in, steps to count, and [conditions] the labels do not express (e.g. `phonePose: FLAT`), copied into segments.
 */
@Serializable
data class ProtocolStep(
    val id: String,
    val activity: ActivityClass? = null,
    val location: PhoneLocation,
    val seconds: Int,
    val instruction: LocalizedText,
    val title: LocalizedText? = null,
    val prepareSeconds: Int = 0,
    val optional: Boolean = false,
    @SerialName("countSteps") val countSteps: Int? = null,
    val conditions: Map<String, String> = emptyMap(),
) {
    init {
        require(ID.matches(id)) { "Step id '$id' must match ${ID.pattern}" }
        require(activity == null || activity in ActivityClass.MODEL_V1) { "Step $id: $activity is not a recording label" }
        require(seconds in 5..3_600) { "Step $id: seconds must be 5…3600" }
        require(prepareSeconds in 0..600) { "Step $id: prepareSeconds must be 0…600" }
        require(countSteps == null || countSteps > 0) { "Step $id: countSteps must be positive" }
        conditions.forEach { (k, v) ->
            require(CONDITION.matches(k) && CONDITION.matches(v)) { "Step $id: condition '$k: $v' must match ${CONDITION.pattern}" }
        }
    }

    val label: LocalizedText get() = title ?: instruction

    private companion object {
        val ID = Regex("[a-z][a-z0-9_]{0,47}")
        val CONDITION = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
    }
}

/**
 * Metadata asked before every recording and written to the sidecar. [subject] is a code such as P1, never a name;
 * trousers, chair and desk are free text.
 */
@Serializable
data class RecordingMetadata(
    val subject: String,
    val pocketSide: PocketSide? = null,
    val screenFacing: ScreenFacing? = null,
    val phoneTop: PhoneTop? = null,
    val trousers: String? = null,
    val chair: String? = null,
    val desk: String? = null,
    val notes: String? = null,
) {
    init {
        require(SUBJECT.matches(subject)) { "Subject code must look like P1, P2, …" }
    }

    val orientation: String? get() = if (screenFacing != null && phoneTop != null) "${screenFacing.name}_${phoneTop.name}" else null

    private companion object {
        val SUBJECT = Regex("P[0-9]{1,2}")
    }
}

enum class PocketSide { LEFT, RIGHT }

/** Which way the screen faces in the pocket. */
enum class ScreenFacing { THIGH, OUTWARD }

/** Where the top edge of the phone points in the pocket. */
enum class PhoneTop { UP, DOWN }
