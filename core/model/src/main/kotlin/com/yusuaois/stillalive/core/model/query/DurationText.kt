package com.yusuaois.stillalive.core.model.query

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Durations in JSON: `<integer><unit>` with units s, m, h, d, optionally negative — e.g. `10m`, `24h`, `-1d`. */
object DurationText {
    private val PATTERN = Regex("""^(-?)(\d+)([smhd])$""")

    fun parse(text: String): Duration {
        val match = PATTERN.matchEntire(text.trim()) ?: throw IllegalArgumentException("Invalid duration '$text' (expected e.g. 30s, 10m, 24h, -1d)")
        val (sign, number, unit) = match.destructured
        val amount = number.toLong()
        val duration = when (unit) {
            "s" -> amount.seconds
            "m" -> amount.minutes
            "h" -> amount.hours
            else -> amount.days
        }
        return if (sign == "-") -duration else duration
    }

    fun format(duration: Duration): String {
        val sign = if (duration.isNegative()) "-" else ""
        val abs = duration.absoluteValue
        val ms = abs.inWholeMilliseconds
        return sign + when {
            ms % 86_400_000L == 0L -> "${ms / 86_400_000L}d"
            ms % 3_600_000L == 0L -> "${ms / 3_600_000L}h"
            ms % 60_000L == 0L -> "${ms / 60_000L}m"
            ms % 1_000L == 0L -> "${ms / 1_000L}s"
            else -> throw IllegalArgumentException("Duration $duration has no whole-second representation")
        }
    }
}

object DurationTextSerializer : KSerializer<Duration> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("DurationText", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Duration) = encoder.encodeString(DurationText.format(value))
    override fun deserialize(decoder: Decoder): Duration = DurationText.parse(decoder.decodeString())
}
