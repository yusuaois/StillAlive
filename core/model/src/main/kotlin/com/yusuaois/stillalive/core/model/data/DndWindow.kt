package com.yusuaois.stillalive.core.model.data

import com.yusuaois.stillalive.core.model.json.ModelJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * One Do-Not-Disturb window: a name, local start and end "HH:mm" and the weekday codes ([DAY_CODES]) it starts on.
 * An [end] at or before [start] ends the next day; such a window belongs to the day it starts on.
 */
@Serializable
data class DndWindow(
    val name: String,
    val start: String,
    val end: String,
    val days: List<String> = DAY_CODES,
) {
    init {
        require(name.isNotBlank() && name.length <= MAX_NAME) { "DND window name must be 1–$MAX_NAME characters" }
        require(LocalTime.parse(start) != LocalTime.parse(end)) { "DND window $name is empty" }
        require(days.isNotEmpty() && days.all { it in DAY_CODES } && days.toSet().size == days.size) { "DND window $name has invalid days $days" }
    }

    val window: DailyWindow get() = DailyWindow.parse(start, end)

    val weekdays: Set<DayOfWeek> get() = days.mapTo(mutableSetOf()) { DayOfWeek.entries[DAY_CODES.indexOf(it)] }

    /** The occurrence that starts on [date], or null if the window does not apply on that weekday. */
    fun occurrence(date: LocalDate, zone: ZoneId): LongRange? = if (date.dayOfWeek in weekdays) window.occurrence(date, zone) else null

    /** End (exclusive, epoch ms) of the occurrence that contains [at], or null if [at] is outside the window. */
    fun activeUntil(at: Long, zone: ZoneId): Long? {
        val today = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        return listOf(today.minusDays(1), today).mapNotNull { occurrence(it, zone) }.filter { at in it }.maxOfOrNull { it.last + 1 }
    }

    companion object {
        val DAY_CODES = listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")
        const val MAX_NAME = 40
        const val MAX_WINDOWS = 8
        private val listSerializer = ListSerializer(serializer())

        fun encode(windows: List<DndWindow>): String = ModelJson.encodeToString(listSerializer, windows)

        /** The windows in [json], or null if it is not a valid list (at most [MAX_WINDOWS]). */
        fun decode(json: String): List<DndWindow>? =
            runCatching { ModelJson.decodeFromString(listSerializer, json) }.getOrNull()?.takeIf { it.size <= MAX_WINDOWS }

        /** End (epoch ms) of the DND period containing [at], following overlapping or adjoining windows; null if none. */
        fun quietUntil(windows: List<DndWindow>, at: Long, zone: ZoneId): Long? {
            var end = windows.mapNotNull { it.activeUntil(at, zone) }.maxOrNull() ?: return null
            repeat(MAX_WINDOWS * 8) {
                val next = windows.mapNotNull { it.activeUntil(end, zone) }.maxOrNull() ?: return end
                if (next <= end) return end
                end = next
            }
            return end
        }
    }
}
