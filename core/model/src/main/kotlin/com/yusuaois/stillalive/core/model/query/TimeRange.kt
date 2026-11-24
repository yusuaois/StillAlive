package com.yusuaois.stillalive.core.model.query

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
import kotlinx.serialization.json.long
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.time.Duration

/**
 * A time range relative to the session clock. JSON: `"today"`, `"yesterday"`, `"this_week"`, `"last:24h"`,
 * `"days:7"` or `{"from": epochMs, "to": epochMs}`; resolved against the clock and its zone by [resolve].
 */
@Serializable(with = TimeRangeSerializer::class)
sealed interface TimeRange {
    /** [local midnight, now) */
    data object Today : TimeRange

    /** [midnight − 1 d, midnight) */
    data object Yesterday : TimeRange

    /** [Monday 00:00, now) — ISO weeks */
    data object ThisWeek : TimeRange

    /** [now − duration, now) */
    data class Last(val duration: Duration) : TimeRange {
        init { require(duration.isPositive()) { "Last(...) needs a positive duration" } }
    }

    /** The last [count] local days including today: [midnight − (count − 1) d, now) */
    data class Days(val count: Int) : TimeRange {
        init { require(count in 1..366) { "Days(count) must be within 1..366" } }
    }

    /** [from, to) in epoch ms */
    data class Absolute(val from: Long, val to: Long) : TimeRange {
        init { require(to >= from) { "Absolute range must not end before it starts" } }
    }

    companion object {
        fun parse(text: String): TimeRange = when {
            text == "today" -> Today
            text == "yesterday" -> Yesterday
            text == "this_week" -> ThisWeek
            text.startsWith("last:") -> Last(DurationText.parse(text.removePrefix("last:")))
            text.startsWith("days:") -> Days(text.removePrefix("days:").toIntOrNull() ?: throw IllegalArgumentException("Invalid range '$text'"))
            else -> throw IllegalArgumentException("Invalid range '$text' (today, yesterday, this_week, last:<duration>, days:<n>)")
        }

        fun format(range: TimeRange): String? = when (range) {
            Today -> "today"
            Yesterday -> "yesterday"
            ThisWeek -> "this_week"
            is Last -> "last:" + DurationText.format(range.duration)
            is Days -> "days:${range.count}"
            is Absolute -> null
        }

        /**
         * Resolves [range] against [now] in [zone] to absolute `[from, to)` epoch ms. Ranges ending "now" end at
         * now + 1 ms, so a record at the current instant is included; whole-day offsets shift on the calendar (DST-safe).
         */
        fun resolve(range: TimeRange, offset: Duration?, now: Long, zone: ZoneId): Pair<Long, Long> {
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            fun startOf(date: LocalDate) = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val end = now + 1
            val (from, to) = when (range) {
                Today -> startOf(today) to end
                Yesterday -> startOf(today.minusDays(1)) to startOf(today)
                ThisWeek -> startOf(today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))) to end
                is Last -> (now - range.duration.inWholeMilliseconds) to end
                is Days -> startOf(today.minusDays(range.count - 1L)) to end
                is Absolute -> range.from to range.to
            }
            if (offset == null || offset == Duration.ZERO) return from to to
            val ms = offset.inWholeMilliseconds
            return if (ms % 86_400_000L == 0L) {
                val days = ms / 86_400_000L
                shiftDays(from, days, zone) to shiftDays(to, days, zone)
            } else {
                (from + ms) to (to + ms)
            }
        }

        private fun shiftDays(t: Long, days: Long, zone: ZoneId): Long =
            Instant.ofEpochMilli(t).atZone(zone).plusDays(days).toInstant().toEpochMilli()
    }
}

object TimeRangeSerializer : KSerializer<TimeRange> {
    override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

    override fun serialize(encoder: Encoder, value: TimeRange) {
        val json = encoder as? JsonEncoder ?: error("TimeRange can only be written as JSON")
        val element = when (value) {
            is TimeRange.Absolute -> JsonObject(mapOf("from" to JsonPrimitive(value.from), "to" to JsonPrimitive(value.to)))
            else -> JsonPrimitive(TimeRange.format(value))
        }
        json.encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): TimeRange {
        val json = decoder as? JsonDecoder ?: error("TimeRange can only be read from JSON")
        return when (val element = json.decodeJsonElement()) {
            is JsonPrimitive -> TimeRange.parse(element.content)
            is JsonObject -> TimeRange.Absolute(
                from = element.getValue("from").jsonPrimitive.long,
                to = element.getValue("to").jsonPrimitive.long,
            )
            else -> throw IllegalArgumentException("Invalid range $element")
        }
    }
}
