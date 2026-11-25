package com.yusuaois.stillalive.feature.hydration

import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.EnumOption
import com.yusuaois.stillalive.core.pluginapi.SettingField
import com.yusuaois.stillalive.core.pluginapi.SettingsSchema
import com.yusuaois.stillalive.core.pluginapi.SettingsValues
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** IDs of the hydration namespace; core IDs are referenced by their contract strings. */
object HydrationIds {
    val STEPS = MetricId("core.activity.steps")

    val INTAKE_EVENT = EventType("hydration.intake")
    val ROUND_STARTED = EventType("hydration.round_started")
    val ROUND_FOLLOW_UP = EventType("hydration.round_follow_up")
    val ROUND_ENDED = EventType("hydration.round_ended")

    val INTAKE = MetricId("hydration.intake")
    val GOAL = MetricId("hydration.goal")
    val PROGRESS = MetricId("hydration.progress")
    val EXPECTED = MetricId("hydration.expected")
    val DEFICIT = MetricId("hydration.deficit")
    val ACTIVITY_EXTRA = MetricId("hydration.activity_extra")
    val NEXT_REMINDER = MetricId("hydration.next_reminder_at")
    val ROUNDS = MetricId("hydration.rounds")
    val ROUNDS_RESPONDED = MetricId("hydration.rounds_responded")
    val RESPONSE_RATE = MetricId("hydration.response_rate")

    val REMINDER_REASON = StateId("hydration.reminder_reason")

    val TIMING_DECISION = EventType("hydration.timing_decision")
    val TIMING_OUTCOME = EventType("hydration.timing_outcome")
    val TIMING_GUARD = EventType("hydration.timing_guard")
    val SCREEN = StateId("core.device.screen")

    const val CATEGORY = "hydration.drink"
    const val REMINDER_KEY = "drink"
    const val ACTION_INTAKE = "intake"
    const val ACTION_EDIT = "edit_intake"
    const val ACTION_DELETE = "delete_intake"

    const val BUTTON_LOG = "log"
    const val BUTTON_LATER = "later"
    const val BUTTON_IGNORE = "ignore"
}

/** Where an intake was recorded (`hydration.intake.source`). */
enum class IntakeSource { NOTIFICATION, DASHBOARD, MANUAL, SCRIPT, SIMULATED }

/** Standard: a fixed interval after the last drink; Smart: the deficit model with the activity of the last 30 min. */
enum class ReminderMode { STANDARD, SMART }

/** Why the next drink reminder is where it is (`hydration.reminder_reason`, shown on the Hydration page). */
enum class ReminderReason {
    STANDARD_INTERVAL, SMART_DEFICIT, SMART_ACTIVE, SMART_MAX_GAP, SMART_CATCH_UP,
    WAITING, FOLLOW_UP, HELD_BACK, OUTSIDE_AWAKE,
    WAIT_MOMENT_10, WAIT_MOMENT_15, WAIT_MOMENT_20,
    ;

    companion object {
        fun waitingFor(maxWait: Duration): ReminderReason = when {
            maxWait.inWholeMinutes <= 10 -> WAIT_MOMENT_10
            maxWait.inWholeMinutes <= 15 -> WAIT_MOMENT_15
            else -> WAIT_MOMENT_20
        }
    }
}

/** How a reminder round ended (`hydration.round_ended.reason`). */
enum class RoundEnd(val id: String) {
    LOGGED("logged"), IGNORED("ignored"), DISMISSED("dismissed"), NO_RESPONSE("no_response"), INTERRUPTED("interrupted"),
}

/** Default values of the hydration plugin, defined in one place. */
object HydrationDefaults {
    const val GOAL_ML = 2_000
    val MODE = ReminderMode.SMART
    val STANDARD_INTERVAL = 60.minutes
    /** About 6 ml per walking minute at roughly 100 steps/min. */
    const val STEP_BONUS_ML_PER_1000 = 60
    const val GLASS_ML = 250
    val MIN_GAP = 30.minutes
    val MAX_GAP = 120.minutes
    const val LARGE_DEFICIT_FACTOR = 2.0
    val LATER = 15.minutes
    val FOLLOW_UP = 15.minutes
    val RESPONSE_WINDOW = 30.minutes
    const val ADAPTIVE_TIMING = true
    val MAX_WAIT = 20.minutes
    const val QUICK_1_ML = 150
    const val QUICK_2_ML = 250
    const val QUICK_3_ML = 500

    val RECALCULATION = 5.minutes
    val ACTIVITY_WINDOW = 30.minutes
    val REMINDER_EXPIRY = 60.minutes
    val ACTIVE_EARLIER = 5.minutes
    const val MAX_SINGLE_INTAKE_ML = 2_000
}

data class HydrationConfig(
    val goalMl: Int = HydrationDefaults.GOAL_ML,
    val mode: ReminderMode = HydrationDefaults.MODE,
    val standardInterval: Duration = HydrationDefaults.STANDARD_INTERVAL,
    val stepBonusMlPer1000: Int = HydrationDefaults.STEP_BONUS_ML_PER_1000,
    val glassMl: Int = HydrationDefaults.GLASS_ML,
    val minGap: Duration = HydrationDefaults.MIN_GAP,
    val maxGap: Duration = HydrationDefaults.MAX_GAP,
    val largeDeficitFactor: Double = HydrationDefaults.LARGE_DEFICIT_FACTOR,
    val later: Duration = HydrationDefaults.LATER,
    val followUp: Duration = HydrationDefaults.FOLLOW_UP,
    val responseWindow: Duration = HydrationDefaults.RESPONSE_WINDOW,
    val adaptiveTiming: Boolean = HydrationDefaults.ADAPTIVE_TIMING,
    val maxWait: Duration = HydrationDefaults.MAX_WAIT,
    val quickMl: List<Int> = listOf(HydrationDefaults.QUICK_1_ML, HydrationDefaults.QUICK_2_ML, HydrationDefaults.QUICK_3_ML),
) {
    val adaptive: Boolean get() = mode == ReminderMode.SMART && adaptiveTiming

    val effectiveMaxGap: Duration get() = if (maxGap < minGap) minGap else maxGap

    val followUpVisible: Duration get() = maxOf(responseWindow - followUp, 5.minutes)
}

object HydrationSettings {
    const val GOAL = "daily_goal"
    const val MODE = "mode"
    const val STANDARD_INTERVAL = "standard_interval"
    const val STEP_BONUS = "step_bonus"
    const val GLASS = "glass"
    const val MIN_GAP = "min_gap"
    const val MAX_GAP = "max_gap"
    const val LARGE_DEFICIT_FACTOR = "large_deficit_factor"
    const val LATER = "later"
    const val FOLLOW_UP = "follow_up"
    const val RESPONSE_WINDOW = "response_window"
    const val ADAPTIVE_TIMING = "adaptive_timing"
    const val MAX_WAIT = "max_wait"
    const val QUICK_1 = "quick_1"
    const val QUICK_2 = "quick_2"
    const val QUICK_3 = "quick_3"

    private const val MIN = 60_000L
    private fun t(en: String, de: String, zh: String) = LocalizedText.of(en, de, zh)

    val schema = SettingsSchema(
        listOf(
            SettingField.IntField(
                GOAL, t("Daily drinking goal", "Tägliches Trinkziel", "每日喝水目标"),
                help = t("The goal of the completion rate. Changing it updates the rate at once.", "Ziel der Erreichungsrate. Eine Änderung aktualisiert die Rate sofort.", "完成度所用的目标。修改后完成度会立即更新。"),
                default = HydrationDefaults.GOAL_ML, min = 500, max = 5_000, step = 100, unit = "ml", healthRelated = true,
            ),
            SettingField.EnumField(
                MODE, t("Reminder mode", "Erinnerungsmodus", "提醒模式"),
                help = t(
                    "Standard: a fixed time after your last drink. Smart: when about a glass is missing, earlier after activity.",
                    "Standard: feste Zeit nach dem letzten Getränk. Smart: wenn etwa ein Glas fehlt, nach Aktivität früher.",
                    "标准：上次喝水后固定时间提醒。智能：大约差一杯水时提醒，活动后提前。",
                ),
                default = HydrationDefaults.MODE.name,
                options = listOf(EnumOption(ReminderMode.STANDARD.name, t("Standard", "Standard", "标准")), EnumOption(ReminderMode.SMART.name, t("Smart", "Smart", "智能"))),
            ),
            SettingField.DurationField(
                STANDARD_INTERVAL, t("Standard: remind after", "Standard: erinnern nach", "标准：多久后提醒"),
                defaultMs = HydrationDefaults.STANDARD_INTERVAL.inWholeMilliseconds, minMs = 15 * MIN, maxMs = 240 * MIN,
            ),
            SettingField.BoolField(
                ADAPTIVE_TIMING, t("Smart: adaptive timing", "Smart: lernender Zeitpunkt", "智能：自适应时机"),
                help = t(
                    "Learns when you answer best: sends a due reminder now or waits until you get up or unlock your phone — never more reminders. If waiting clearly works worse than sending at once, it sends at once for a week and then tries again.",
                    "Lernt, wann du am ehesten reagierst: sendet eine fällige Erinnerung sofort oder wartet, bis du aufstehst oder das Handy entsperrst – nie mehr Erinnerungen. Klappt Warten deutlich schlechter als sofort senden, sendet es eine Woche lang sofort und versucht es dann erneut.",
                    "学习你什么时候最容易回应：到期的提醒立即发送，或等到你起身或解锁手机再发送——绝不会增加提醒次数。如果等待明显不如立即发送，就在一周内都立即发送，之后再重新尝试。",
                ),
                default = HydrationDefaults.ADAPTIVE_TIMING,
            ),
            SettingField.EnumField(
                MAX_WAIT, t("Smart: wait for a good moment at most", "Smart: höchstens auf einen guten Moment warten", "智能：等待合适时机最长"),
                default = HydrationDefaults.MAX_WAIT.inWholeMinutes.toString(),
                options = AdaptiveTiming.MAX_WAIT_CHOICES.map { EnumOption(it.toString(), t("$it min", "$it Min.", "$it 分钟")) },
            ),
            SettingField.IntField(
                STEP_BONUS, t("Smart: extra per 1 000 steps", "Smart: zusätzlich pro 1 000 Schritte", "智能：每 1 000 步多喝"),
                help = t("Activity brings reminders forward; it does not change your goal.", "Aktivität zieht Erinnerungen vor; dein Ziel ändert sich nicht.", "活动会让提醒提前；不会改变你的目标。"),
                default = HydrationDefaults.STEP_BONUS_ML_PER_1000, min = 0, max = 300, step = 10, unit = "ml", healthRelated = true,
            ),
            SettingField.IntField(
                GLASS, t("Glass (the \"Log\" button)", "Glas (Taste „Eintragen“)", "一杯的量（“记录”按钮）"),
                help = t("Smart mode reminds when about this much is missing.", "Smart erinnert, wenn etwa so viel fehlt.", "智能模式在大约差这么多时提醒。"),
                default = HydrationDefaults.GLASS_ML, min = 100, max = 1_000, step = 50, unit = "ml",
            ),
            SettingField.DurationField(
                MIN_GAP, t("Smart: at least between reminders", "Smart: mindestens zwischen Erinnerungen", "智能：两次提醒至少间隔"),
                defaultMs = HydrationDefaults.MIN_GAP.inWholeMilliseconds, minMs = 15 * MIN, maxMs = 120 * MIN,
            ),
            SettingField.DurationField(
                MAX_GAP, t("Smart: at most between reminders", "Smart: höchstens zwischen Erinnerungen", "智能：两次提醒最多间隔"),
                defaultMs = HydrationDefaults.MAX_GAP.inWholeMilliseconds, minMs = 30 * MIN, maxMs = 240 * MIN,
            ),
            SettingField.DecimalField(
                LARGE_DEFICIT_FACTOR, t("Smart: emphasise from a deficit of (glasses)", "Smart: hervorheben ab einem Rückstand von (Gläsern)", "智能：落后多少杯时加强提醒"),
                default = HydrationDefaults.LARGE_DEFICIT_FACTOR, min = 1.5, max = 4.0, step = 0.5,
            ),
            SettingField.DurationField(
                LATER, t("\"Later\" reminds again after", "„Später“ erinnert erneut nach", "“稍后”在多久后再次提醒"),
                defaultMs = HydrationDefaults.LATER.inWholeMilliseconds, minMs = 10 * MIN, maxMs = 120 * MIN,
            ),
            SettingField.DurationField(
                FOLLOW_UP, t("Follow-up without an answer after", "Nachfrage ohne Antwort nach", "无回应时多久后跟进"),
                defaultMs = HydrationDefaults.FOLLOW_UP.inWholeMilliseconds, minMs = 5 * MIN, maxMs = 60 * MIN,
            ),
            SettingField.DurationField(
                RESPONSE_WINDOW, t("Response counts within", "Reaktion zählt innerhalb von", "多长时间内算作回应"),
                help = t("For the reminder response rate.", "Für die Reaktionsrate auf Erinnerungen.", "用于计算提醒回应率。"),
                defaultMs = HydrationDefaults.RESPONSE_WINDOW.inWholeMilliseconds, minMs = 10 * MIN, maxMs = 120 * MIN,
            ),
            SettingField.IntField(QUICK_1, t("Quick add 1", "Schnell eintragen 1", "快速记录 1"), default = HydrationDefaults.QUICK_1_ML, min = 50, max = 1_000, step = 50, unit = "ml"),
            SettingField.IntField(QUICK_2, t("Quick add 2", "Schnell eintragen 2", "快速记录 2"), default = HydrationDefaults.QUICK_2_ML, min = 50, max = 1_000, step = 50, unit = "ml"),
            SettingField.IntField(QUICK_3, t("Quick add 3", "Schnell eintragen 3", "快速记录 3"), default = HydrationDefaults.QUICK_3_ML, min = 50, max = 1_000, step = 50, unit = "ml"),
        ),
    )

    fun config(v: SettingsValues) = HydrationConfig(
        goalMl = v.int(GOAL),
        mode = ReminderMode.valueOf(v.string(MODE)),
        standardInterval = v.long(STANDARD_INTERVAL).milliseconds,
        stepBonusMlPer1000 = v.int(STEP_BONUS),
        glassMl = v.int(GLASS),
        minGap = v.long(MIN_GAP).milliseconds,
        maxGap = v.long(MAX_GAP).milliseconds,
        largeDeficitFactor = v.double(LARGE_DEFICIT_FACTOR),
        later = v.long(LATER).milliseconds,
        followUp = v.long(FOLLOW_UP).milliseconds,
        responseWindow = v.long(RESPONSE_WINDOW).milliseconds,
        adaptiveTiming = v.bool(ADAPTIVE_TIMING),
        maxWait = v.string(MAX_WAIT).toInt().minutes,
        quickMl = listOf(v.int(QUICK_1), v.int(QUICK_2), v.int(QUICK_3)),
    )
}
