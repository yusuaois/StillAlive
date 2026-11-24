package com.yusuaois.stillalive.core.model.data

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * A daily local-time window such as the awake window 07:00–23:00 or quiet hours 22:00–08:00 (wraps past midnight
 * when [end] <= [start]).
 */
data class DailyWindow(val start: LocalTime, val end: LocalTime) {

    val wrapsMidnight: Boolean get() = !end.isAfter(start)

    /** The epoch-ms interval [from, to) of the occurrence that starts on [date]. */
    fun occurrence(date: LocalDate, zone: ZoneId): LongRange {
        val from = date.atTime(start).atZone(zone).toInstant().toEpochMilli()
        val endDate = if (wrapsMidnight) date.plusDays(1) else date
        val to = endDate.atTime(end).atZone(zone).toInstant().toEpochMilli()
        return from until to
    }

    companion object {
        fun parse(start: String, end: String) = DailyWindow(LocalTime.parse(start), LocalTime.parse(end))
    }
}
