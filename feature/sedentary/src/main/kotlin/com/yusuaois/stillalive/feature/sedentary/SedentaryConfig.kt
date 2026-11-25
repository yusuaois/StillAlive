package com.yusuaois.stillalive.feature.sedentary

import com.yusuaois.stillalive.core.model.data.DailyWindow
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.SettingField
import com.yusuaois.stillalive.core.pluginapi.SettingsSchema
import com.yusuaois.stillalive.core.pluginapi.SettingsValues
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** IDs of the sedentary namespace; core IDs are referenced by their contract strings. */
object SedentaryIds {
    val POSTURE = StateId("core.activity.posture")
    val BOUT = StateId("sedentary.bout")

    val BOUT_STARTED = EventType("sedentary.bout_started")
    val BREAK = EventType("sedentary.break")
    val COMPLIED = EventType("sedentary.reminder_complied")

    val CURRENT_BOUT = MetricId("sedentary.current_bout_duration")
    val SITTING_TIME = MetricId("sedentary.sitting_time")
    val STANDING_TIME = MetricId("sedentary.standing_time")
    val ACTIVE_TIME = MetricId("sedentary.active_time")
    val LONGEST_BOUT = MetricId("sedentary.longest_bout")
    val LONG_BOUTS = MetricId("sedentary.long_bouts_count")
    val BREAKS = MetricId("sedentary.breaks_count")
    val RATIO = MetricId("sedentary.ratio")
    val COMPLIANCE = MetricId("sedentary.compliance_rate")
    val THRESHOLD = MetricId("sedentary.reminder_threshold")

    const val CATEGORY = "sedentary.break"
    const val REMINDER_KEY = "bout"
}

/** Default values of the sedentary plugin, defined in one place. */
object SedentaryDefaults {
    val THRESHOLD = 45.minutes
    val REPEAT_AFTER = 15.minutes
    val SNOOZE = 15.minutes
    val MIN_BOUT_START = 60.seconds
    val MIN_BREAK = 60.seconds
    val UNKNOWN_TOLERANCE = 120.seconds
    const val WORK_START = "08:00"
    const val WORK_END = "20:00"

    val LONG_BOUT = 30.minutes
    val COMPLIANCE_WINDOW = 5.minutes
}

data class SedentaryConfig(
    val threshold: Duration = SedentaryDefaults.THRESHOLD,
    val repeatAfter: Duration = SedentaryDefaults.REPEAT_AFTER,
    val snooze: Duration = SedentaryDefaults.SNOOZE,
    val minBoutStart: Duration = SedentaryDefaults.MIN_BOUT_START,
    val minBreak: Duration = SedentaryDefaults.MIN_BREAK,
    val unknownTolerance: Duration = SedentaryDefaults.UNKNOWN_TOLERANCE,
    val workHours: DailyWindow = DailyWindow.parse(SedentaryDefaults.WORK_START, SedentaryDefaults.WORK_END),
)

object SedentarySettings {
    const val THRESHOLD = "threshold"
    const val REPEAT_AFTER = "repeat_after"
    const val SNOOZE = "snooze"
    const val MIN_BOUT_START = "min_bout_start"
    const val MIN_BREAK = "min_break"
    const val UNKNOWN_TOLERANCE = "unknown_tolerance"
    const val WORK_START = "work_start"
    const val WORK_END = "work_end"

    private val MIN = 60_000L
    private val S = 1_000L

    val schema = SettingsSchema(
        listOf(
            SettingField.DurationField(
                THRESHOLD, LocalizedText.of("Remind after sitting for", "Erinnern nach einer Sitzdauer von", "坐了多久后提醒"),
                defaultMs = SedentaryDefaults.THRESHOLD.inWholeMilliseconds, minMs = 20 * MIN, maxMs = 120 * MIN, healthRelated = true,
            ),
            SettingField.DurationField(
                REPEAT_AFTER, LocalizedText.of("Remind again after", "Erneut erinnern nach", "多久后再次提醒"),
                defaultMs = SedentaryDefaults.REPEAT_AFTER.inWholeMilliseconds, minMs = 5 * MIN, maxMs = 60 * MIN, healthRelated = true,
            ),
            SettingField.DurationField(
                SNOOZE, LocalizedText.of("Snooze", "Später erinnern", "稍后提醒"),
                defaultMs = SedentaryDefaults.SNOOZE.inWholeMilliseconds, minMs = 5 * MIN, maxMs = 60 * MIN,
            ),
            SettingField.DurationField(
                MIN_BOUT_START, LocalizedText.of("Sitting counts from", "Sitzen zählt ab", "坐多久算作久坐"),
                help = LocalizedText.of("Sitting or lying for at least this long starts a sitting bout.", "So lange sitzen oder liegen beginnt eine Sitzphase.", "坐着或躺着至少这么久，才开始一个久坐时段。"),
                defaultMs = SedentaryDefaults.MIN_BOUT_START.inWholeMilliseconds, minMs = 30 * S, maxMs = 300 * S, displayUnit = "s", healthRelated = true,
            ),
            SettingField.DurationField(
                MIN_BREAK, LocalizedText.of("A break counts from", "Eine Pause zählt ab", "休息多久才算"),
                help = LocalizedText.of("Standing or moving for at least this long ends a sitting bout.", "So lange stehen oder sich bewegen beendet eine Sitzphase.", "站着或走动至少这么久，才结束一个久坐时段。"),
                defaultMs = SedentaryDefaults.MIN_BREAK.inWholeMilliseconds, minMs = 30 * S, maxMs = 600 * S, displayUnit = "s", healthRelated = true,
            ),
            SettingField.DurationField(
                UNKNOWN_TOLERANCE, LocalizedText.of("Tolerated unclear posture", "Tolerierte unklare Haltung", "可容忍的姿态不明时长"),
                help = LocalizedText.of("A bout ends without a break if the posture stays unknown longer than this.", "Bleibt die Haltung länger unklar, endet die Sitzphase ohne Pause.", "如果姿态不明的时间超过这个值，久坐时段结束，但不算休息。"),
                defaultMs = SedentaryDefaults.UNKNOWN_TOLERANCE.inWholeMilliseconds, minMs = 0, maxMs = 600 * S, displayUnit = "s",
            ),
            SettingField.TimeOfDayField(WORK_START, LocalizedText.of("Remind from", "Erinnern ab", "提醒开始于"), default = SedentaryDefaults.WORK_START),
            SettingField.TimeOfDayField(WORK_END, LocalizedText.of("Remind until", "Erinnern bis", "提醒结束于"), default = SedentaryDefaults.WORK_END),
        ),
    )

    fun config(v: SettingsValues) = SedentaryConfig(
        threshold = v.long(THRESHOLD).milliseconds,
        repeatAfter = v.long(REPEAT_AFTER).milliseconds,
        snooze = v.long(SNOOZE).milliseconds,
        minBoutStart = v.long(MIN_BOUT_START).milliseconds,
        minBreak = v.long(MIN_BREAK).milliseconds,
        unknownTolerance = v.long(UNKNOWN_TOLERANCE).milliseconds,
        workHours = DailyWindow(v.time(WORK_START), v.time(WORK_END)),
    )
}
