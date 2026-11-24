package com.yusuaois.stillalive.core.sensing.recording

import com.yusuaois.stillalive.core.model.activity.ActivityClass
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** FREE: labels tapped by hand on the debug page; PROTOCOL: labels written by the protocol runner. */
enum class RecordingMode {
    FREE,
    PROTOCOL,
}

@Serializable
data class SidecarDevice(val manufacturer: String, val model: String, val sdk: Int)

@Serializable
data class SidecarLabelChange(val at: Long, val activity: ActivityClass?, val location: PhoneLocation?, val segment: Int?)

/**
 * JSON sidecar `rec-<…>.json` of a recording, rewritten whenever a segment changes so that a recording cut short by
 * process death still describes itself. Times in epoch ms; [transitionMs] and [screenOffTimeoutMs] in ms.
 */
@Serializable
data class RecordingSidecar(
    val format: String = RecordingWriter.FORMAT,
    val appVersion: String? = null,
    val device: SidecarDevice,
    val sensors: Map<String, Map<String, String>> = emptyMap(),
    val resampling: String = RESAMPLING,
    val timeBase: String = TIME_BASE,
    val zone: String,
    val startedAt: Long,
    val endedAt: Long? = null,
    val rows: Long = 0,
    val columns: List<String> = RecordingWriter.COLUMNS,
    val mode: RecordingMode,
    val transitionMs: Long,
    val metadata: RecordingMetadata? = null,
    val protocol: RecordingProtocol? = null,
    val segments: List<ProtocolSegment> = emptyList(),
    val labelChanges: List<SidecarLabelChange> = emptyList(),
    val protocolCompleted: Boolean? = null,
    val screenOffTimeoutMs: Long? = null,
    val contextSources: Map<String, String> = emptyMap(),
) {
    fun encode(): String = JSON.encodeToString(serializer(), this)

    companion object {
        const val RESAMPLING = "linear interpolation onto a 20 ms grid at epoch multiples of 20 ms; no interpolation across gaps > 100 ms"
        const val TIME_BASE = "epoch ms (UTC) of the grid points; sensor timestamps (boot time) anchored to the session clock"

        val JSON = Json {
            prettyPrint = true
            encodeDefaults = true
            explicitNulls = true
            ignoreUnknownKeys = true
        }

        fun decode(text: String): RecordingSidecar = JSON.decodeFromString(serializer(), text)

        fun changesOf(timeline: List<LabelChange>): List<SidecarLabelChange> =
            timeline.map { SidecarLabelChange(it.at, it.labels.activity, it.labels.location, it.labels.segment) }
    }
}
