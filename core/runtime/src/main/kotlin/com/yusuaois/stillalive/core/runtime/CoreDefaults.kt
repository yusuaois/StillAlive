package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.model.data.DailyWindow
import com.yusuaois.stillalive.core.model.data.DndWindow
import com.yusuaois.stillalive.core.ml.v2.PersonalCalibration
import kotlinx.serialization.json.JsonPrimitive
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.notify.ReminderPolicySettings
import com.yusuaois.stillalive.core.pluginapi.SettingField
import com.yusuaois.stillalive.core.pluginapi.SettingsSchema
import com.yusuaois.stillalive.core.pluginapi.SettingsValues
import com.yusuaois.stillalive.core.pluginapi.UserProfile
import java.time.LocalTime
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** The core's defaults; every configurable health-related value is defined only here. */
object CoreDefaults {
    const val QUIET_START = "22:00"
    const val QUIET_END = "08:00"
    const val SLEEP_WINDOW_NAME = "Sleep"
    val DND_WINDOWS = listOf(DndWindow(SLEEP_WINDOW_NAME, QUIET_START, QUIET_END))
    const val AWAKE_START = "07:00"
    const val AWAKE_END = "23:00"
    val MIN_GAP = 10.minutes
    const val PER_CATEGORY_PER_HOUR = 4
    val MERGE_WINDOW = 10.minutes
    const val RETENTION_DAYS = 90
    const val DEMO_HISTORY_DAYS = 14
    val PRESUMED_SITTING_CAP = 2.hours
}

/** Settings of the core (owner `core`), shown on the generated settings page next to the plugins' settings. */
object CoreSettings {
    const val DND_WINDOWS = "dnd_windows"
    const val LEGACY_QUIET_START = "quiet_start"
    const val LEGACY_QUIET_END = "quiet_end"
    const val AWAKE_START = "awake_start"
    const val AWAKE_END = "awake_end"
    const val MIN_GAP = "min_gap"
    const val CATEGORY_CAP = "category_cap"
    const val MERGE_WINDOW = "merge_window"
    const val RETENTION_DAYS = "retention_days"
    const val DEMO_HISTORY_DAYS = "demo_history_days"
    const val PRESUMED_SITTING_CAP = "presumed_sitting_cap"
    /** [PersonalCalibration] as JSON; written by the calibration itself, not a schema field. */
    const val ACTIVITY_CALIBRATION = "activity_calibration"

    private const val MINUTE = 60_000L

    val schema = SettingsSchema(
        listOf(
            SettingField.TimeWindowsField(
                DND_WINDOWS, LocalizedText.of("Do not disturb", "Nicht stören", "免打扰"),
                help = LocalizedText.of(
                    "No notifications during these times (e.g. sleep, meetings); reminders wait until the end.",
                    "Keine Benachrichtigungen in diesen Zeiten (z. B. Schlaf, Besprechung); Erinnerungen warten bis zum Ende.",
                    "这些时段内不发通知（例如睡觉、开会）；提醒会等到时段结束。",
                ),
                default = CoreDefaults.DND_WINDOWS,
            ),
            SettingField.TimeOfDayField(
                AWAKE_START, LocalizedText.of("Usually awake from", "Üblicherweise wach ab", "通常醒来时间"),
                help = LocalizedText.of("Sedentary time is only counted while you are awake.", "Sitzzeit wird nur im Wachzeitraum gezählt.", "只在清醒时段统计久坐时间。"),
                default = CoreDefaults.AWAKE_START, healthRelated = true,
            ),
            SettingField.TimeOfDayField(AWAKE_END, LocalizedText.of("Usually awake until", "Üblicherweise wach bis", "通常入睡时间"), default = CoreDefaults.AWAKE_END, healthRelated = true),
            SettingField.DurationField(
                MIN_GAP, LocalizedText.of("Minimum gap between notifications", "Mindestabstand zwischen Benachrichtigungen", "两条通知的最小间隔"),
                defaultMs = CoreDefaults.MIN_GAP.inWholeMilliseconds, minMs = 0, maxMs = 60 * MINUTE,
            ),
            SettingField.IntField(
                CATEGORY_CAP, LocalizedText.of("Notifications per category and hour", "Benachrichtigungen pro Kategorie und Stunde", "每类每小时的通知数"),
                default = CoreDefaults.PER_CATEGORY_PER_HOUR, min = 1, max = 12,
            ),
            SettingField.DurationField(
                MERGE_WINDOW, LocalizedText.of("Merge reminders due within", "Erinnerungen zusammenfassen innerhalb von", "合并多长时间内到期的提醒"),
                defaultMs = CoreDefaults.MERGE_WINDOW.inWholeMilliseconds, minMs = 0, maxMs = 30 * MINUTE,
            ),
            SettingField.IntField(
                RETENTION_DAYS, LocalizedText.of("Keep data for", "Daten aufbewahren für", "数据保留时长"),
                default = CoreDefaults.RETENTION_DAYS, min = 7, max = 365, unit = "d",
            ),
            SettingField.IntField(
                DEMO_HISTORY_DAYS, LocalizedText.of("Demo history (replay only)", "Demo-Verlauf (nur Wiedergabe)", "演示历史（仅限回放）"),
                help = LocalizedText.of("Simulated past days before a replay; 0 = off.", "Simulierte Vortage vor einer Wiedergabe; 0 = aus.", "回放前模拟的过去天数；0 = 关闭。"),
                default = CoreDefaults.DEMO_HISTORY_DAYS, min = 0, max = 60, unit = "d",
            ),
        ),
    )

    val defaults: SettingsValues = SettingsValues(schema, emptyMap())

    val recognitionSchema = SettingsSchema(
        listOf(
            SettingField.DurationField(
                PRESUMED_SITTING_CAP, LocalizedText.of("Count a put-down phone as sitting for at most", "Abgelegtes Handy höchstens so lange als Sitzen zählen", "放下的手机最多按坐着计算"),
                help = LocalizedText.of(
                    "If you sat before putting the phone down (or used it since), the time counts as sitting — until this long without touching it.",
                    "Wenn du vor dem Ablegen gesessen (oder das Handy seither benutzt) hast, zählt die Zeit als Sitzen — bis so lange ohne Berührung.",
                    "如果你放下手机前在坐着（或之后用过手机），这段时间会算作坐着——直到这么长时间没有碰手机为止。",
                ),
                defaultMs = CoreDefaults.PRESUMED_SITTING_CAP.inWholeMilliseconds, minMs = 15 * MINUTE, maxMs = 8 * 60 * MINUTE,
                healthRelated = true,
            ),
        ),
    )

    fun recognitionValues(stored: Map<String, JsonPrimitive>): SettingsValues =
        SettingsValues(recognitionSchema, stored.mapNotNull { (k, v) -> recognitionSchema.field(k)?.validate(v)?.let { k to it } }.toMap())

    fun presumedSittingCapMs(stored: Map<String, JsonPrimitive>): Long = recognitionValues(stored).long(PRESUMED_SITTING_CAP)

    private val calibrationJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    /** The stored calibration, or null (none, or unreadable). */
    fun calibration(stored: Map<String, JsonPrimitive>): PersonalCalibration? =
        stored[ACTIVITY_CALIBRATION]?.content?.let { runCatching { calibrationJson.decodeFromString(PersonalCalibration.serializer(), it) }.getOrNull() }

    fun encode(calibration: PersonalCalibration): JsonPrimitive = JsonPrimitive(calibrationJson.encodeToString(PersonalCalibration.serializer(), calibration))

    /** The core settings from what the store holds (invalid values fall back to the defaults). */
    fun values(stored: Map<String, JsonPrimitive>): SettingsValues =
        SettingsValues(schema, migrateLegacy(stored).mapNotNull { (k, v) -> schema.field(k)?.validate(v)?.let { k to it } }.toMap())

    /**
     * Older versions stored one quiet-hours window as `quiet_start`/`quiet_end`; while no DND windows are stored, it is
     * read as the daily window "Sleep".
     */
    fun migrateLegacy(stored: Map<String, JsonPrimitive>): Map<String, JsonPrimitive> {
        if (DND_WINDOWS in stored) return stored
        val start = stored[LEGACY_QUIET_START]?.content
        val end = stored[LEGACY_QUIET_END]?.content
        if (start == null && end == null) return stored
        val sleep = runCatching { DndWindow(CoreDefaults.SLEEP_WINDOW_NAME, start ?: CoreDefaults.QUIET_START, end ?: CoreDefaults.QUIET_END) }.getOrNull()
            ?: return stored
        return stored + (DND_WINDOWS to JsonPrimitive(DndWindow.encode(listOf(sleep))))
    }

    fun policy(v: SettingsValues) = ReminderPolicySettings(
        dnd = v.windows(DND_WINDOWS),
        minGapMs = v.long(MIN_GAP),
        perCategoryPerHour = v.int(CATEGORY_CAP),
        mergeWindowMs = v.long(MERGE_WINDOW),
    )

    fun profile(v: SettingsValues) = UserProfile(awake = DailyWindow(v.time(AWAKE_START), v.time(AWAKE_END)), dnd = v.windows(DND_WINDOWS))

    fun demoHistoryDays(v: SettingsValues): Int = v.int(DEMO_HISTORY_DAYS)

    val defaultAwake = DailyWindow(LocalTime.parse(CoreDefaults.AWAKE_START), LocalTime.parse(CoreDefaults.AWAKE_END))
}
