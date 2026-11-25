package com.yusuaois.stillalive.feature.safety

import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.SettingField
import com.yusuaois.stillalive.core.pluginapi.SettingsSchema
import com.yusuaois.stillalive.core.pluginapi.SettingsValues
import java.time.LocalTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** IDs of the safety namespace; core IDs are referenced by their contract strings. */
object SafetyIds {
    val LAST_SIGNAL_AT = MetricId("core.liveness.last_signal_at")
    val SIGNAL_EVENT = EventType("core.liveness.signal")
    val SENSING_STATUS = StateId("core.sensing.status")
    val BATTERY = MetricId("core.device.battery")
    val CHARGING = StateId("core.device.charging")
    val PLACEMENT = StateId("core.activity.placement")

    val STATUS = StateId("safety.status")
    val ALERT_SINCE = MetricId("safety.alert_since")
    val THRESHOLD = MetricId("safety.threshold")
    val CHECK_STARTED = EventType("safety.check_started")
    val ESCALATED = EventType("safety.escalated")
    val CONTACT = EventType("safety.contact")
    val CHECK_ENDED = EventType("safety.check_ended")
    val PAUSED = EventType("safety.paused")
    val BATTERY_LOW = EventType("safety.battery_low")

    const val CATEGORY = "safety.check"
    const val INFO_CATEGORY = "safety.info"
    const val BATTERY_CATEGORY = "safety.battery"
    const val REMINDER_KEY = "check"
    const val INFO_KEY = "contact"
    const val BATTERY_KEY = "battery"

    const val ACTION_OK = "im_ok"
    const val ACTION_PAUSE = "pause"
    const val ACTION_RESUME = "resume"
    /** Debug builds only: starts the check now, with `stepMinutes` (1–10) between the steps. */
    const val ACTION_DEBUG_CHECK = "debug_check"
    const val BUTTON_OK = "im_ok"
}

/** Values of the `safety.status` state. */
enum class SafetyStatus { OFF, NOT_SET_UP, WATCHING, NOT_NOW, DO_NOT_DISTURB, PAUSED, SENSING_OFF, CHECKING, ALERTING, CONTACTED }

/** Values of the `reason` field of `safety.check_ended`. */
enum class CheckEnd(val id: String) { SIGNAL("signal"), IM_OK("im_ok"), PAUSED("paused"), DISABLED("disabled"), RESTART("restart") }

/** Default values of the safety plugin, defined in one place. */
object SafetyDefaults {
    const val ENABLED = false
    const val DEMO_MODE = true
    const val ALERT_PLATFORM = false
    val MIN_THRESHOLD: Duration = 2.hours
    val TO_FULL_SCREEN: Duration = 10.minutes
    val TO_CONTACT: Duration = 10.minutes
    const val ACTIVE_START = "08:00"
    const val ACTIVE_END = "22:00"
    val AWAY_PAUSE: Duration = 2.hours
    const val SLEEP_UNTIL = "07:00"

    val LEARNING_WINDOW: Duration = 28.days
    const val GAP_QUANTILE = 0.95
    const val ACTIVE_PROBABILITY = 0.5
    /** Weight of the default active hours, in days, while there is little history. */
    const val PRIOR_DAYS = 2.0
    const val MIN_GAP_SAMPLES = 10
    val TICK: Duration = 1.minutes
    /** Battery share (0–1) at or below which an unplugged phone gets the low-battery warning. */
    const val LOW_BATTERY = 0.15
    /** Battery share (0–1) at which the warning is armed again; plugging in also re-arms it. */
    const val BATTERY_REARM = 0.20
    /** Factor on the silence threshold while the phone lies off the body. */
    const val OFF_BODY_FACTOR = 1.5
}

object SafetySettings {
    const val ENABLED = "enabled"
    const val CONTACT_NAME = "contact_name"
    const val CONTACT_PHONE = "contact_phone"
    const val DEMO_MODE = "demo_mode"
    const val ALERT_PLATFORM = "alert_platform"
    const val MIN_THRESHOLD = "min_threshold"
    const val TO_FULL_SCREEN = "to_full_screen"
    const val TO_CONTACT = "to_contact"
    const val ACTIVE_START = "active_start"
    const val ACTIVE_END = "active_end"

    private const val MIN = 60_000L
    private fun t(en: String, de: String, zh: String) = LocalizedText.of(en, de, zh)

    val schema = SettingsSchema(
        listOf(
            SettingField.BoolField(
                ENABLED, t("Safety check", "Sicherheitscheck", "安全确认"),
                help = t("Off by default. Not a medical or emergency service — in an emergency call 112.", "Standardmäßig aus. Kein medizinischer Dienst und kein Notruf – im Notfall 112 wählen.", "默认关闭。这不是医疗或急救服务，紧急情况请拨打 112。"),
                default = SafetyDefaults.ENABLED,
            ),
            SettingField.TextField(CONTACT_NAME, t("Emergency contact", "Notfallkontakt", "紧急联系人"), default = "", maxLength = 40, pattern = "[\\p{L}0-9 .'-]{0,40}"),
            SettingField.TextField(
                CONTACT_PHONE, t("Their phone number", "Telefonnummer", "对方的电话号码"),
                help = t("International format, e.g. +49 151 2345678.", "Internationales Format, z. B. +49 151 2345678.", "国际格式，例如 +49 151 2345678。"),
                default = "", maxLength = 20, pattern = "\\+?[0-9 ]{0,20}",
            ),
            SettingField.BoolField(
                DEMO_MODE, t("Demo mode (no real SMS)", "Demomodus (keine echte SMS)", "演示模式（不发送真实短信）"),
                help = t("Shows the text that would be sent instead of sending it.", "Zeigt den Text, der gesendet würde, statt ihn zu senden.", "只显示会发送的内容，而不真正发送。"),
                default = SafetyDefaults.DEMO_MODE,
            ),
            SettingField.BoolField(
                ALERT_PLATFORM, t("Also alert on the service platform", "Auch auf der Service-Plattform alarmieren", "同时在服务平台上报警"),
                help = t(
                    "When the company dashboard export is on, step 3 also raises the alarm \"No sign of life\" for this phone on the service operator's platform — only the time of the last sign. Off by default: the export of health totals and an emergency alarm serve different purposes.",
                    "Ist der Export zum Firmen-Dashboard an, löst Stufe 3 zusätzlich den Alarm „Kein Lebenszeichen“ für dieses Handy auf der Plattform des Service-Betreibers aus – nur mit der Zeit des letzten Lebenszeichens. Standardmäßig aus: Gesundheitssummen und ein Notfallalarm haben verschiedene Zwecke.",
                    "企业看板导出开启时，第 3 步还会在服务运营方的平台上为这部手机发出“无活动迹象”警报——只包含最后一次活动迹象的时间。默认关闭：导出健康汇总数据和紧急警报的用途不同。",
                ),
                default = SafetyDefaults.ALERT_PLATFORM,
            ),
            SettingField.DurationField(
                MIN_THRESHOLD, t("Ask after at least", "Nachfragen frühestens nach", "至少多久后询问"),
                help = t("Without any sign of activity during your usual active hours; longer if your routine has longer quiet times.", "Ohne Lebenszeichen während deiner üblichen aktiven Zeit; länger, wenn deine Routine längere Ruhezeiten hat.", "在你平常活跃的时段里没有任何活动迹象；如果你的作息中有更长的安静时间，则会更长。"),
                defaultMs = SafetyDefaults.MIN_THRESHOLD.inWholeMilliseconds, minMs = 30 * MIN, maxMs = 6 * 60 * MIN, displayUnit = "h",
            ),
            SettingField.DurationField(
                TO_FULL_SCREEN, t("Alarm with sound after", "Alarm mit Ton nach", "多久后发出带声音的警报"),
                defaultMs = SafetyDefaults.TO_FULL_SCREEN.inWholeMilliseconds, minMs = 2 * MIN, maxMs = 60 * MIN,
            ),
            SettingField.DurationField(
                TO_CONTACT, t("Then notify the contact after", "Dann den Kontakt benachrichtigen nach", "再过多久通知联系人"),
                defaultMs = SafetyDefaults.TO_CONTACT.inWholeMilliseconds, minMs = 2 * MIN, maxMs = 60 * MIN,
            ),
            SettingField.TimeOfDayField(
                ACTIVE_START, t("Usually active from", "Üblicherweise aktiv ab", "通常活跃开始于"),
                help = t("Used until StillAlive has learned your routine.", "Gilt, bis StillAlive deine Routine gelernt hat.", "在 StillAlive 学会你的作息之前使用。"),
                default = SafetyDefaults.ACTIVE_START,
            ),
            SettingField.TimeOfDayField(ACTIVE_END, t("Usually active until", "Üblicherweise aktiv bis", "通常活跃结束于"), default = SafetyDefaults.ACTIVE_END),
        ),
    )

    fun config(v: SettingsValues) = SafetyConfig(
        enabled = v.bool(ENABLED),
        contactName = v.string(CONTACT_NAME).trim(),
        contactPhone = v.string(CONTACT_PHONE).replace(" ", ""),
        demoMode = v.bool(DEMO_MODE),
        alertPlatform = v.bool(ALERT_PLATFORM),
        minThreshold = v.long(MIN_THRESHOLD).milliseconds,
        toFullScreen = v.long(TO_FULL_SCREEN).milliseconds,
        toContact = v.long(TO_CONTACT).milliseconds,
        activeStart = v.time(ACTIVE_START),
        activeEnd = v.time(ACTIVE_END),
    )
}

data class SafetyConfig(
    val enabled: Boolean = SafetyDefaults.ENABLED,
    val contactName: String = "",
    val contactPhone: String = "",
    val demoMode: Boolean = SafetyDefaults.DEMO_MODE,
    val alertPlatform: Boolean = SafetyDefaults.ALERT_PLATFORM,
    val minThreshold: Duration = SafetyDefaults.MIN_THRESHOLD,
    val toFullScreen: Duration = SafetyDefaults.TO_FULL_SCREEN,
    val toContact: Duration = SafetyDefaults.TO_CONTACT,
    val activeStart: LocalTime = LocalTime.parse(SafetyDefaults.ACTIVE_START),
    val activeEnd: LocalTime = LocalTime.parse(SafetyDefaults.ACTIVE_END),
) {
    val isSetUp: Boolean get() = demoMode || (contactName.isNotBlank() && contactPhone.length >= 6)
}
