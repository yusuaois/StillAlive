package com.yusuaois.stillalive.feature.safety

import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.data.ExportPolicy
import com.yusuaois.stillalive.core.model.data.FieldSpec
import com.yusuaois.stillalive.core.model.data.FieldType
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.Resolution
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.data.StateValue
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.data.ValueType
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.pluginapi.ActionDescriptor
import com.yusuaois.stillalive.core.pluginapi.CoreChannels
import com.yusuaois.stillalive.core.pluginapi.DataScope
import com.yusuaois.stillalive.core.pluginapi.EscalationPlan
import com.yusuaois.stillalive.core.pluginapi.PluginKind
import com.yusuaois.stillalive.core.pluginapi.PluginManifest
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Manifest of the safety plugin: its states, metrics, events, reminder categories, actions and widgets. */
object SafetyManifest {
    val ID = PluginId("safety")
    private fun t(en: String, de: String, zh: String) = LocalizedText.of(en, de, zh)

    private fun status(s: SafetyStatus, en: String, de: String, zh: String, hint: String? = null) = StateValue(s.name, t(en, de, zh), colorHint = hint)

    val manifest = PluginManifest(
        id = ID,
        displayName = t("Safety check", "Sicherheitscheck", "安全确认"),
        version = "1.0.0",
        description = t(
            "Off by default. If there is unusually long no sign of activity during your usual active hours, StillAlive asks you, then alarms, then notifies your emergency contact. Not a medical or emergency service — in an emergency call 112.",
            "Standardmäßig aus. Gibt es während deiner üblichen aktiven Zeit ungewöhnlich lange kein Lebenszeichen, fragt StillAlive nach, alarmiert dann und benachrichtigt zuletzt deinen Notfallkontakt. Kein medizinischer Dienst und kein Notruf – im Notfall 112 wählen.",
            "默认关闭。如果在你平常活跃的时段里异常长时间没有任何活动迹象，StillAlive 会先询问你，然后报警，最后通知你的紧急联系人。这不是医疗或急救服务，紧急情况请拨打 112。",
        ),
        kind = PluginKind.BUILT_IN,
        requiredCapabilities = setOf(Capability.NOTIFICATIONS),
        optionalCapabilities = setOf(Capability.SEND_ALERTS, Capability.FULL_SCREEN_ALERTS),
        dataAccess = setOf(DataScope("core.liveness.*"), DataScope("core.sensing.*"), DataScope("core.device.*"), DataScope("core.activity.placement")),
        metrics = listOf(
            MetricDescriptor(
                SafetyIds.ALERT_SINCE, t("Alert: no sign since", "Alarm: kein Lebenszeichen seit", "警报：自此时起无活动迹象"),
                t("Time of the last sign of life while the contact is notified; 0 otherwise", "Zeit des letzten Lebenszeichens, solange der Kontakt benachrichtigt ist; sonst 0", "已通知联系人期间，最后一次活动迹象的时间；否则为 0"),
                Units.EPOCH_MILLISECOND, ValueType.TIMESTAMP, setOf(Aggregation.LAST), Aggregation.LAST, Resolution.PerEvent, MetricSource.Points, ID,
                export = ExportPolicy.onChange(
                    "safetyAlertSince",
                    t(
                        "only while \"Also alert on the service platform\" is on in the safety check, and only during an alarm",
                        "nur wenn „Auch auf der Service-Plattform alarmieren“ im Sicherheitscheck an ist, und nur während eines Alarms",
                        "只有在安全确认中打开“同时在服务平台上报警”时，并且只在报警期间",
                    ),
                ),
            ),
            MetricDescriptor(
                SafetyIds.THRESHOLD, t("Check after silence of", "Nachfrage nach Stille von", "静默多久后确认"),
                t("The silence after which the check starts now (learned routine, at least the minimum)", "Die Stille, nach der der Check jetzt beginnt", "当前静默多久后开始确认（根据学到的作息，至少为最小值）"),
                Units.MILLISECOND, ValueType.DURATION, setOf(Aggregation.LAST), Aggregation.LAST, Resolution.PerEvent, MetricSource.Points, ID,
            ),
        ),
        states = listOf(
            StateDescriptor(
                SafetyIds.STATUS, t("Safety check", "Sicherheitscheck", "安全确认"), t("What the safety check is doing", "Was der Sicherheitscheck gerade tut", "安全确认当前在做什么"),
                listOf(
                    status(SafetyStatus.OFF, "Off", "Aus", "关闭", "neutral"),
                    status(SafetyStatus.NOT_SET_UP, "Emergency contact missing", "Notfallkontakt fehlt", "缺少紧急联系人", "warning"),
                    status(SafetyStatus.WATCHING, "Watching", "Aktiv", "监测中"),
                    status(SafetyStatus.NOT_NOW, "Not now (usually asleep)", "Gerade nicht (üblicherweise Schlaf)", "现在不监测（通常在睡觉）", "neutral"),
                    status(SafetyStatus.DO_NOT_DISTURB, "Do not disturb: watching, a check waits until the end", "„Nicht stören“: aktiv, eine Nachfrage wartet bis zum Ende", "免打扰：仍在监测，询问会等到免打扰结束", "neutral"),
                    status(SafetyStatus.PAUSED, "Paused", "Pausiert", "已暂停", "neutral"),
                    status(SafetyStatus.SENSING_OFF, "Sensing is off", "Erfassung ist aus", "检测已关闭", "warning"),
                    status(SafetyStatus.CHECKING, "Asking: are you OK?", "Frage: Alles in Ordnung?", "正在询问：你还好吗？", "warning"),
                    status(SafetyStatus.ALERTING, "Alarm on the phone", "Alarm auf dem Handy", "手机正在报警", "warning"),
                    status(SafetyStatus.CONTACTED, "Emergency contact notified", "Notfallkontakt benachrichtigt", "已通知紧急联系人", "warning"),
                ),
                owner = ID,
            ),
        ),
        events = listOf(
            EventDescriptor(
                SafetyIds.CHECK_STARTED, t("Check started", "Check gestartet", "确认已开始"), t("No sign of life for longer than usual", "Länger als üblich kein Lebenszeichen", "没有活动迹象的时间比平常更长"),
                listOf(
                    FieldSpec("since", FieldType.LONG, Units.EPOCH_MILLISECOND), FieldSpec("lastSign", FieldType.LONG, Units.EPOCH_MILLISECOND),
                    FieldSpec("thresholdMs", FieldType.LONG, Units.MILLISECOND),
                    FieldSpec("offBody", FieldType.BOOL, required = false),
                    FieldSpec("debug", FieldType.BOOL, required = false),
                ),
                ID,
            ),
            EventDescriptor(
                SafetyIds.ESCALATED, t("Check escalated", "Check eskaliert", "确认已升级"), t("Step 2 (alarm) or 3 (contact)", "Stufe 2 (Alarm) oder 3 (Kontakt)", "第 2 步（报警）或第 3 步（联系人）"),
                listOf(FieldSpec("step", FieldType.INT), FieldSpec("lastSign", FieldType.LONG, Units.EPOCH_MILLISECOND)), ID,
            ),
            EventDescriptor(
                SafetyIds.CONTACT, t("Contact notified", "Kontakt benachrichtigt", "已通知联系人"), t("Message to the emergency contact (or, in demo mode, what would have been sent)", "Nachricht an den Notfallkontakt (im Demomodus: was gesendet würde)", "发给紧急联系人的消息（演示模式下为本来会发送的内容）"),
                listOf(
                    FieldSpec("demo", FieldType.BOOL), FieldSpec("result", FieldType.ENUM, enumValues = listOf("SENT", "DEMO", "UNAVAILABLE")),
                    FieldSpec("reason", FieldType.STRING, required = false), FieldSpec("text", FieldType.STRING),
                ),
                ID,
            ),
            EventDescriptor(
                SafetyIds.CHECK_ENDED, t("Check ended", "Check beendet", "确认已结束"), t("A sign of life, \"I'm OK\", a pause or switching off ended the check", "Ein Lebenszeichen, „Mir geht's gut“, eine Pause oder Ausschalten beendete den Check", "活动迹象、“我没事”、暂停或关闭结束了确认"),
                listOf(
                    FieldSpec("reason", FieldType.ENUM, enumValues = CheckEnd.entries.map { it.id }), FieldSpec("step", FieldType.INT),
                    FieldSpec("durationMs", FieldType.LONG, Units.MILLISECOND),
                ),
                ID,
            ),
            EventDescriptor(
                SafetyIds.PAUSED, t("Paused", "Pausiert", "已暂停"), t("Away or asleep until a time; 0 = resumed", "Unterwegs oder Schlaf bis zu einer Zeit; 0 = fortgesetzt", "外出或睡觉到某个时间；0 = 已继续"),
                listOf(FieldSpec("until", FieldType.LONG, Units.EPOCH_MILLISECOND), FieldSpec("reason", FieldType.ENUM, enumValues = listOf("AWAY", "SLEEP", "RESUMED"))), ID,
            ),
            EventDescriptor(
                SafetyIds.BATTERY_LOW, t("Battery low", "Akku schwach", "电量低"), t("The battery reached the warning level while the safety check is on", "Der Akku erreichte die Warnschwelle, während der Sicherheitscheck an ist", "安全确认开启期间电量降到了警告值"),
                listOf(FieldSpec("level", FieldType.DOUBLE, Units.RATIO)), ID,
            ),
        ),
        settings = SafetySettings.schema,
        reminderCategories = listOf(
            ReminderCategory(
                SafetyIds.CATEGORY, t("Safety check", "Sicherheitscheck", "安全确认"), t("\"Are you OK?\" and the alarm", "„Alles in Ordnung?“ und der Alarm", "“你还好吗？”和报警"),
                defaultPriority = Priority.CRITICAL, channel = CoreChannels.SAFETY,
            ),
            ReminderCategory(
                SafetyIds.INFO_CATEGORY, t("Safety check messages", "Sicherheitscheck-Meldungen", "安全确认消息"), t("What was sent to the emergency contact", "Was an den Notfallkontakt ging", "发给紧急联系人的内容"),
                defaultPriority = Priority.CRITICAL, channel = CoreChannels.SAFETY,
            ),
            ReminderCategory(
                SafetyIds.BATTERY_CATEGORY, t("Safety check: battery", "Sicherheitscheck: Akku", "安全确认：电量"), t("Charge the phone so the safety check keeps working", "Handy laden, damit der Sicherheitscheck weiter funktioniert", "给手机充电，让安全确认继续工作"),
                defaultPriority = Priority.HIGH,
            ),
        ),
        actions = listOf(
            ActionDescriptor(SafetyIds.ACTION_OK, t("I'm OK", "Mir geht's gut", "我没事")),
            ActionDescriptor(SafetyIds.ACTION_PAUSE, t("Pause", "Pausieren", "暂停")),
            ActionDescriptor(SafetyIds.ACTION_RESUME, t("Resume", "Fortsetzen", "继续监测")),
            ActionDescriptor(EscalationPlan.ACTION, t("Escalation step", "Eskalationsstufe", "升级步骤")),
            ActionDescriptor(SafetyIds.ACTION_DEBUG_CHECK, t("Test: start the check now", "Test: Check jetzt starten", "测试：立即开始确认")),
        ),
    )

    val statusWidget = WidgetSpec(
        id = "safety-status", preset = "status", title = t("Safety check", "Sicherheitscheck", "安全确认"),
        bindings = buildJsonObject { putJsonObject("value") { put("state", SafetyIds.STATUS.value) } },
    )

    val pauseWidget = WidgetSpec(
        id = "safety-pause", preset = "actions", title = t("Safety check: pause", "Sicherheitscheck: Pause", "安全确认：暂停"), span = 2,
        options = buildJsonObject {
            putJsonArray("buttons") {
                addJsonObject {
                    putJsonObject("label") {
                        put("en", "Away (${SafetyDefaults.AWAY_PAUSE.inWholeHours} h)")
                        put("de", "Unterwegs (${SafetyDefaults.AWAY_PAUSE.inWholeHours} h)")
                        put("zh", "外出（${SafetyDefaults.AWAY_PAUSE.inWholeHours} 小时）")
                    }
                    put("action", SafetyIds.ACTION_PAUSE)
                    putJsonObject("args") {
                        put("reason", "AWAY")
                        put("minutes", SafetyDefaults.AWAY_PAUSE.inWholeMinutes)
                    }
                }
                addJsonObject {
                    putJsonObject("label") {
                        put("en", "Sleeping (until ${SafetyDefaults.SLEEP_UNTIL})")
                        put("de", "Schlafen (bis ${SafetyDefaults.SLEEP_UNTIL})")
                        put("zh", "睡觉（到 ${SafetyDefaults.SLEEP_UNTIL}）")
                    }
                    put("action", SafetyIds.ACTION_PAUSE)
                    putJsonObject("args") {
                        put("reason", "SLEEP")
                        put("until", SafetyDefaults.SLEEP_UNTIL)
                    }
                }
                addJsonObject {
                    putJsonObject("label") {
                        put("en", "Resume")
                        put("de", "Fortsetzen")
                        put("zh", "继续监测")
                    }
                    put("action", SafetyIds.ACTION_RESUME)
                }
            }
        },
    )
}
