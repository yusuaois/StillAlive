package com.yusuaois.stillalive.core.sensing.replay

import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.text.LocalizedText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Replay scenario: activity steps from a local [start] time "HH:mm" on the replay day, using [subjects]
 * (empty = all, rotated per step).
 */
@Serializable
data class Scenario(
    val id: String,
    val name: LocalizedText,
    val description: LocalizedText? = null,
    val start: String,
    val subjects: List<Int> = emptyList(),
    val seed: Long = 0,
    val steps: List<ScenarioStep>,
) {
    init {
        require(steps.isNotEmpty()) { "Scenario $id has no steps" }
        LocalTime.parse(start)
    }

    val totalMinutes: Double get() = steps.sumOf { it.minutes }

    /** Epoch ms of the scenario start on [date] in [zone]. */
    fun startEpochMs(date: LocalDate, zone: ZoneId): Long =
        date.atTime(LocalTime.parse(start)).atZone(zone).toInstant().toEpochMilli()

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String): Scenario = json.decodeFromString(serializer(), text)
    }
}

@Serializable
data class ScenarioStep(val activity: ActivityClass, val minutes: Double, val note: String? = null) {
    init {
        require(minutes > 0) { "Step minutes must be positive" }
        require(activity in ActivityClass.MODEL_V1) { "Replay data has no $activity" }
    }
}
