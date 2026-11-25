package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.model.data.ExportPolicy
import com.yusuaois.stillalive.core.datahub.DataCatalog
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.data.FieldSpec
import com.yusuaois.stillalive.core.model.data.FieldType
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.PrivacyClass
import com.yusuaois.stillalive.core.model.data.Resolution
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.data.StateValue
import com.yusuaois.stillalive.core.model.data.StreamDescriptor
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.data.ValueType
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.CoreChannels
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import com.yusuaois.stillalive.core.pluginapi.ReminderOutcomeKind

/** Values of `core.activity.placement`; the recognizer's `Placement` names. */
object Placement {
    const val POCKET = "POCKET"
    const val HAND = "HAND"
    const val OFF_BODY = "OFF_BODY"
}

/** The IDs of the core namespace. */
object CoreIds {
    val ACTIVITY_CLASS = StateId("core.activity.class")
    val POSTURE = StateId("core.activity.posture")
    val PLACEMENT = StateId("core.activity.placement")
    val SENSING_STATUS = StateId("core.sensing.status")
    val SCREEN = StateId("core.device.screen")
    val CHARGING = StateId("core.device.charging")
    val CALL = StateId("core.device.call")
    val MEDIA = StateId("core.device.media")
    val HEADSET = StateId("core.device.headset")

    val POSTURE_CHANGED = EventType("core.activity.posture_changed")
    val SESSION_STARTED = EventType("core.session.started")
    val SESSION_STOPPED = EventType("core.session.stopped")
    val HISTORY_GENERATED = EventType("core.demo.history_generated")
    val SENSING_DEGRADED = EventType("core.sensing.degraded")
    val APP_INTERACTION = EventType("core.app.interaction")
    val LIVENESS_SIGNAL = EventType("core.liveness.signal")
    val PLUGIN_STATE_CHANGED = EventType("core.plugin.state_changed")
    val DATA_CLEARED = EventType("core.data.cleared")
    val TEST_DIARY = EventType("core.test_diary")

    val STEPS = MetricId("core.activity.steps")
    val STEPS_SOFTWARE = MetricId("core.activity.steps_sw")
    val STEPS_DETECTOR = MetricId("core.activity.steps_detector")
    val SENSING_COVERAGE = MetricId("core.sensing.coverage")
    val REMINDERS_FIRED = MetricId("core.reminder.fired_count")
    val LAST_SIGNAL_AT = MetricId("core.liveness.last_signal_at")
    val BATTERY = MetricId("core.device.battery")

    const val STREAM_ACC = "core.sensor.acc"
    const val STREAM_GYRO = "core.sensor.gyro"
    const val STREAM_STEPS = "core.sensor.steps"
    const val STREAM_FEATURES = "core.window.features"
    const val STREAM_PROBABILITIES = "core.activity.probabilities"
}

/** Reminder categories of the core itself (owner `core`); each maps to one of the core channels. */
object CoreCategories {
    val DEBUG = ReminderCategory(
        id = "core.debug", name = LocalizedText.of("Test notifications", "Testbenachrichtigungen", "测试通知"),
        description = LocalizedText.of("Sent from the debug page", "Von der Debug-Seite gesendet", "从调试页面发送"), channel = CoreChannels.DEBUG,
    )

    val ALL: List<ReminderCategory> = listOf(DEBUG)

    fun find(id: String): ReminderCategory? = ALL.firstOrNull { it.id == id }
}

/** Descriptors of everything the core publishes; registered in every session's catalog. */
object CoreCatalog {
    private val CORE = PluginId.CORE
    private fun t(en: String, de: String, zh: String) = LocalizedText.of(en, de, zh)

    /** State values for [ids], each with its label in every language. */
    private fun values(vararg ids: String) = ids.map { id -> StateValue(id, VALUE_LABELS.getValue(id)) }

    private val VALUE_LABELS: Map<String, LocalizedText> = mapOf(
        "RUNNING" to t("Running", "Läuft", "运行中"),
        "OFF" to t("Off", "Aus", "关闭"),
        "ON" to t("On", "An", "开启"),
        "UNLOCKED" to t("Unlocked", "Entsperrt", "已解锁"),
        "UNPLUGGED" to t("Unplugged", "Nicht angeschlossen", "未接电源"),
        "AC" to t("Charger", "Netzteil", "充电器"),
        "USB" to t("USB", "USB", "USB"),
        "WIRELESS" to t("Wireless", "Kabellos", "无线充电"),
        "DOCK" to t("Dock", "Dock", "底座"),
        "IDLE" to t("No call", "Kein Anruf", "无通话"),
        "RINGING" to t("Ringing", "Klingelt", "来电响铃"),
        "IN_CALL" to t("In a call", "Im Gespräch", "通话中"),
        "STOPPED" to t("Stopped", "Gestoppt", "已停止"),
        "PLAYING" to t("Playing", "Läuft", "播放中"),
        "NONE" to t("None", "Keins", "无"),
        "CONNECTED" to t("Connected", "Verbunden", "已连接"),
    )

    private val OUTCOME_NAMES: Map<ReminderOutcomeKind, LocalizedText> = mapOf(
        ReminderOutcomeKind.SCHEDULED to t("Reminder scheduled", "Erinnerung geplant", "提醒已计划"),
        ReminderOutcomeKind.DEFERRED to t("Reminder deferred", "Erinnerung verschoben", "提醒已推迟"),
        ReminderOutcomeKind.SUPPRESSED to t("Reminder suppressed", "Erinnerung unterdrückt", "提醒被抑制"),
        ReminderOutcomeKind.CANCELLED to t("Reminder cancelled", "Erinnerung abgebrochen", "提醒已取消"),
        ReminderOutcomeKind.FIRED to t("Reminder fired", "Erinnerung ausgelöst", "提醒已触发"),
        ReminderOutcomeKind.SHOWN to t("Reminder shown", "Erinnerung angezeigt", "提醒已显示"),
        ReminderOutcomeKind.BLOCKED to t("Reminder blocked", "Erinnerung blockiert", "提醒被阻止"),
        ReminderOutcomeKind.ACTION to t("Reminder action", "Erinnerungsaktion", "提醒操作"),
        ReminderOutcomeKind.DISMISSED to t("Reminder dismissed", "Erinnerung weggewischt", "提醒被划掉"),
        ReminderOutcomeKind.EXPIRED to t("Reminder expired", "Erinnerung abgelaufen", "提醒已过期"),
        ReminderOutcomeKind.AUTO_RESOLVED to t("Reminder resolved by itself", "Erinnerung von selbst erledigt", "提醒自动解决"),
        ReminderOutcomeKind.ESCALATED to t("Reminder escalated", "Erinnerung eskaliert", "提醒已升级"),
    )
    private fun field(name: String, type: FieldType, required: Boolean = true, unit: String? = null, enum: List<String> = emptyList()) =
        FieldSpec(name, type, unit, required, enum)

    private val postureValues = listOf(
        StateValue(Posture.SEDENTARY.name, t("Sedentary", "Sitzend", "久坐"), "1"),
        StateValue(Posture.STANDING.name, t("Standing", "Stehend", "站着"), "2"),
        StateValue(Posture.ACTIVE.name, t("Active", "Aktiv", "活动中"), "3"),
        StateValue(Posture.UNKNOWN.name, t("Unknown", "Unbekannt", "未知"), "neutral"),
        StateValue(Posture.NOT_CARRIED.name, t("Not carried", "Nicht getragen", "未随身携带"), "neutral"),
    )

    private val activityValues = listOf(
        // colour slots as for postures: sitting and lying 1, standing 2, walking 3; "1h" = slot 1 hatched
        StateValue(ActivityClass.WALKING.name, t("Walking", "Gehen", "行走"), "3"),
        StateValue(ActivityClass.WALKING_UPSTAIRS.name, t("Walking upstairs", "Treppauf gehen", "上楼"), "3"),
        StateValue(ActivityClass.WALKING_DOWNSTAIRS.name, t("Walking downstairs", "Treppab gehen", "下楼"), "3"),
        StateValue(ActivityClass.SITTING.name, t("Sitting", "Sitzen", "坐着"), "1"),
        StateValue(ActivityClass.STANDING.name, t("Standing", "Stehen", "站着"), "2"),
        StateValue(ActivityClass.LYING.name, t("Lying", "Liegen", "躺着"), "1"),
        StateValue(ActivityClass.UNKNOWN.name, t("Unknown", "Unbekannt", "未知"), "neutral"),
        StateValue(ActivityClass.PHONE_STATIONARY.name, t("Phone put down", "Handy abgelegt", "手机已放下"), "neutral"),
        StateValue(ActivityClass.OFF_BODY.name, t("Phone put down", "Handy abgelegt", "手机已放下"), "neutral"),
        StateValue(ActivityClass.PRESUMED_SITTING.name, t("Presumed sitting (phone on the desk)", "Vermutlich sitzend (Handy abgelegt)", "推测在坐（手机在桌上）"), "1h"),
    )

    private val placementValues = listOf(
        StateValue(Placement.POCKET, t("In the trouser pocket", "In der Hosentasche", "在裤兜里")),
        StateValue(Placement.HAND, t("In the hand or elsewhere on the body", "In der Hand oder anderswo am Körper", "在手里或身上其他位置")),
        StateValue(Placement.OFF_BODY, t("Put down", "Abgelegt", "已放下"), "neutral"),
    )

    val states: List<StateDescriptor> = listOf(
        StateDescriptor(CoreIds.ACTIVITY_CLASS, t("Activity", "Aktivität", "活动"), t("Smoothed activity class", "Geglättete Aktivitätsklasse", "平滑后的活动类别"), activityValues, owner = CORE),
        StateDescriptor(CoreIds.POSTURE, t("Posture", "Haltung", "姿态"), t("Sedentary, standing or active", "Sitzend, stehend oder aktiv", "久坐、站立或活动"), postureValues, owner = CORE),
        StateDescriptor(
            CoreIds.PLACEMENT, t("Phone", "Handy", "手机"),
            t("Where the phone is (live sensing with activity recognition v2)", "Wo das Handy ist (Live-Erfassung mit Aktivitätserkennung v2)", "手机在哪里（使用活动识别 v2 的实时检测）"),
            placementValues, owner = CORE,
        ),
        StateDescriptor(CoreIds.SENSING_STATUS, t("Sensing", "Erfassung", "检测"), t("Open while sensing runs", "Offen, solange die Erfassung läuft", "检测运行期间保持开启"), values("RUNNING"), owner = CORE),
        StateDescriptor(CoreIds.SCREEN, t("Screen", "Bildschirm", "屏幕"), t("Screen state", "Bildschirmzustand", "屏幕状态"), values("OFF", "ON", "UNLOCKED"), owner = CORE),
        StateDescriptor(CoreIds.CHARGING, t("Charging", "Laden", "充电"), t("Power source", "Stromquelle", "电源"), values("UNPLUGGED", "AC", "USB", "WIRELESS", "DOCK"), owner = CORE),
        StateDescriptor(CoreIds.CALL, t("Call", "Anruf", "通话"), t("Call state from the audio mode", "Anrufstatus aus dem Audiomodus", "由音频模式得到的通话状态"), values("IDLE", "RINGING", "IN_CALL"), owner = CORE),
        StateDescriptor(CoreIds.MEDIA, t("Media", "Medien", "媒体"), t("Media or game audio playing", "Medien- oder Spielton läuft", "正在播放媒体或游戏声音"), values("STOPPED", "PLAYING"), owner = CORE),
        StateDescriptor(CoreIds.HEADSET, t("Headset", "Headset", "耳机"), t("Headset or headphones connected (Bluetooth, wired, USB)", "Headset oder Kopfhörer verbunden", "已连接耳机（蓝牙、有线、USB）"), values("NONE", "CONNECTED"), owner = CORE),
    )

    private val reminderFields = listOf(
        field("reminderId", FieldType.STRING), field("key", FieldType.STRING), field("pluginId", FieldType.STRING),
        field("category", FieldType.STRING), field("priority", FieldType.ENUM, enum = listOf("LOW", "NORMAL", "HIGH", "CRITICAL")),
        field("dueAt", FieldType.LONG, unit = Units.EPOCH_MILLISECOND), field("mergedWith", FieldType.STRING_LIST, required = false),
        field("reason", FieldType.STRING, required = false), field("deferredUntil", FieldType.LONG, required = false, unit = Units.EPOCH_MILLISECOND),
        field("actionId", FieldType.STRING, required = false), field("latencyMs", FieldType.LONG, required = false, unit = Units.MILLISECOND),
        field("simulated", FieldType.BOOL), field("context", FieldType.OBJECT),
    )

    val events: List<EventDescriptor> = listOf(
        EventDescriptor(
            CoreIds.POSTURE_CHANGED, t("Posture changed", "Haltung geändert", "姿态变化"), t("A new posture segment began", "Ein neuer Haltungsabschnitt hat begonnen", "开始了新的姿态时段"),
            listOf(
                field("from", FieldType.ENUM, required = false, enum = Posture.entries.map { it.name }),
                field("to", FieldType.ENUM, enum = Posture.entries.map { it.name }),
                field("confidence", FieldType.DOUBLE), field("previousDurationMs", FieldType.LONG, unit = Units.MILLISECOND),
            ),
            CORE,
        ),
        EventDescriptor(
            CoreIds.SESSION_STARTED, t("Session started", "Sitzung gestartet", "会话已开始"), t("A runtime session started", "Eine Laufzeitsitzung wurde gestartet", "一个运行会话已开始"),
            listOf(
                field("realm", FieldType.ENUM, enum = Realm.entries.map { it.name }), field("source", FieldType.STRING),
                field("scenario", FieldType.STRING, required = false), field("speed", FieldType.DOUBLE, required = false),
                field("gyro", FieldType.BOOL, required = false), field("steps", FieldType.BOOL, required = false), field("modelId", FieldType.STRING),
                field("demoHistoryDays", FieldType.INT, required = false), field("seed", FieldType.LONG, required = false),
            ),
            CORE,
        ),
        EventDescriptor(CoreIds.SESSION_STOPPED, t("Session stopped", "Sitzung beendet", "会话已结束"), t("A runtime session stopped", "Eine Laufzeitsitzung wurde beendet", "一个运行会话已结束"), listOf(field("reason", FieldType.STRING)), CORE),
        EventDescriptor(
            CoreIds.HISTORY_GENERATED, t("Demo history generated", "Demo-Verlauf erzeugt", "已生成演示历史"), t("Demo-history pre-roll finished", "Vorlauf des Demo-Verlaufs abgeschlossen", "演示历史的预生成已完成"),
            listOf(
                field("days", FieldType.INT), field("seed", FieldType.LONG), field("template", FieldType.STRING),
                field("from", FieldType.LONG, unit = Units.EPOCH_MILLISECOND), field("to", FieldType.LONG, unit = Units.EPOCH_MILLISECOND),
            ),
            CORE,
        ),
        EventDescriptor(CoreIds.SENSING_DEGRADED, t("Sensing degraded", "Erfassung eingeschränkt", "检测受限"), t("A sensor channel is unavailable", "Ein Sensorkanal ist nicht verfügbar", "某个传感器通道不可用"), listOf(field("channel", FieldType.STRING), field("reason", FieldType.STRING)), CORE),
        EventDescriptor(CoreIds.APP_INTERACTION, t("App interaction", "App-Nutzung", "使用 App"), t("The app was opened or resumed", "Die App wurde geöffnet oder fortgesetzt", "App 被打开或回到前台"), listOf(field("kind", FieldType.ENUM, enum = listOf("OPENED", "RESUMED"))), CORE),
        EventDescriptor(
            CoreIds.LIVENESS_SIGNAL, t("Sign of life", "Lebenszeichen", "活动迹象"),
            t(
                "Getting up, steps, phone unlocked, power source changed, app used, a call started or ended, media started or stopped, a headset connected or disconnected; at most one per 5 min",
                "Aufstehen, Schritte, Handy entsperrt, Ladezustand geändert, App genutzt, Anruf begonnen oder beendet, Medien gestartet oder gestoppt, Headset verbunden oder getrennt; höchstens eins pro 5 min",
                "起身、步数、解锁手机、电源变化、使用 App、通话开始或结束、媒体开始或停止、耳机连接或断开；每 5 分钟最多一次",
            ),
            listOf(field("source", FieldType.ENUM, enum = LivenessTracker.SOURCES)), CORE,
        ),
        EventDescriptor(
            CoreIds.PLUGIN_STATE_CHANGED, t("Plugin state changed", "Plugin-Status geändert", "插件状态变化"), t("Lifecycle transition of a plugin", "Lebenszyklus-Übergang eines Plugins", "插件生命周期的状态转换"),
            listOf(field("pluginId", FieldType.STRING), field("from", FieldType.STRING), field("to", FieldType.STRING), field("error", FieldType.STRING, required = false)),
            CORE,
        ),
        EventDescriptor(
            CoreIds.DATA_CLEARED, t("Data cleared", "Daten gelöscht", "数据已清除"), t("Data of a time range was deleted", "Daten eines Zeitraums wurden gelöscht", "删除了一个时间段的数据"),
            listOf(field("from", FieldType.LONG, unit = Units.EPOCH_MILLISECOND), field("to", FieldType.LONG, unit = Units.EPOCH_MILLISECOND)),
            CORE,
        ),
        EventDescriptor(
            CoreIds.TEST_DIARY, t("Test diary", "Testtagebuch", "测试日记"),
            t("Debug builds: the tester tapped \"I sit down\" or \"I stand up\" (reference for the sitting time)", "Debug-Builds: Sitzen/Aufstehen von Hand protokolliert", "调试版：测试者点了“我坐下了”或“我站起来了”（坐着时间的参考）"),
            listOf(field("state", FieldType.ENUM, enum = listOf("SIT", "STAND"))),
            CORE,
        ),
    ) + ReminderOutcomeKind.entries.map { kind ->
        EventDescriptor(
            EventType("core.reminder.${kind.eventName}"), OUTCOME_NAMES.getValue(kind),
            t("Reminder outcome record", "Ergebnisprotokoll einer Erinnerung", "提醒结果记录"),
            reminderFields, CORE,
        )
    }

    val metrics: List<MetricDescriptor> = listOf(
        MetricDescriptor(
            CoreIds.STEPS, t("Steps", "Schritte", "步数"),
            t("Steps taken: the hardware step counter if the phone has one, otherwise software detection from the acceleration (emulator, replay)", "Schritte: Hardware-Schrittzähler, sonst Software-Erkennung aus der Beschleunigung", "步数：手机有硬件计步器时用它，否则由加速度软件检测（模拟器、回放）"),
            Units.STEPS, ValueType.COUNTER, setOf(Aggregation.SUM, Aggregation.COUNT), Aggregation.SUM, Resolution.Sampled(SensingBridge.STEP_BUCKET_MS), MetricSource.Points, CORE,
            export = ExportPolicy.bucket("steps"),
        ),
        MetricDescriptor(
            CoreIds.STEPS_SOFTWARE, t("Steps (software)", "Schritte (Software)", "步数（软件）"),
            t("Steps detected in the acceleration by the app itself; recorded next to the hardware counter for comparison", "Von der App in der Beschleunigung erkannte Schritte (Vergleich mit dem Hardware-Zähler)", "App 自己从加速度中检测到的步数；与硬件计步器一起记录以便比较"),
            Units.STEPS, ValueType.COUNTER, setOf(Aggregation.SUM, Aggregation.COUNT), Aggregation.SUM, Resolution.Sampled(SensingBridge.STEP_BUCKET_MS), MetricSource.Points, CORE,
        ),
        MetricDescriptor(
            CoreIds.STEPS_DETECTOR, t("Steps (step detector)", "Schritte (Schritterkenner)", "步数（步伐检测器）"),
            t("Steps reported one by one by the hardware step detector; absent without one", "Einzeln gemeldete Schritte des Hardware-Schritterkenners", "硬件步伐检测器逐步报告的步数；没有该检测器时为空"),
            Units.STEPS, ValueType.COUNTER, setOf(Aggregation.SUM, Aggregation.COUNT), Aggregation.SUM, Resolution.Sampled(SensingBridge.STEP_BUCKET_MS), MetricSource.Points, CORE,
        ),
        MetricDescriptor(
            CoreIds.SENSING_COVERAGE, t("Sensing coverage", "Erfassungsabdeckung", "检测覆盖率"), t("Share of the range during which sensing ran", "Anteil des Zeitraums, in dem die Erfassung lief", "时间范围内检测在运行的比例"), Units.RATIO,
            ValueType.RATIO, setOf(Aggregation.AVG), Aggregation.AVG, Resolution.Exact,
            MetricSource.TimeShare(CoreIds.SENSING_STATUS, setOf("RUNNING")), CORE,
        ),
        MetricDescriptor(
            CoreIds.REMINDERS_FIRED, t("Reminders", "Erinnerungen", "提醒"), t("Delivered reminders", "Zugestellte Erinnerungen", "已送达的提醒"), Units.COUNT, ValueType.COUNTER,
            setOf(Aggregation.SUM), Aggregation.SUM, Resolution.PerEvent, MetricSource.EventCount(EventFilter("core.reminder.fired")), CORE,
        ),
        MetricDescriptor(
            CoreIds.LAST_SIGNAL_AT, t("Last activity signal", "Letztes Aktivitätssignal", "最后的活动信号"), t("Time of the last sign of life (one point per minute with a signal)", "Zeit des letzten Lebenszeichens", "最后一次活动迹象的时间（有信号的每分钟一个点）"), Units.EPOCH_MILLISECOND,
            ValueType.TIMESTAMP, setOf(Aggregation.LAST), Aggregation.LAST, Resolution.PerEvent, MetricSource.Points, CORE,
        ),
        MetricDescriptor(
            CoreIds.BATTERY, t("Battery", "Akku", "电量"), t("Battery charge (a point when it changes)", "Akkuladung (ein Punkt bei jeder Änderung)", "电池电量（每次变化记一个点）"), Units.RATIO,
            ValueType.RATIO, setOf(Aggregation.LAST, Aggregation.MIN), Aggregation.LAST, Resolution.PerEvent, MetricSource.Points, CORE,
        ),
    )

    val streams: List<StreamDescriptor> = listOf(
        StreamDescriptor(CoreIds.STREAM_ACC, t("Acceleration", "Beschleunigung", "加速度"), t("Including gravity, device frame", "Mit Schwerkraft, Gerätekoordinaten", "含重力，设备坐标系"), "Vec3Frames", Units.METRE_PER_SECOND_SQUARED, "50 Hz", PrivacyClass.RAW, CORE),
        StreamDescriptor(CoreIds.STREAM_GYRO, t("Rotation rate", "Drehrate", "角速度"), t("Angular velocity, device frame", "Winkelgeschwindigkeit, Gerätekoordinaten", "角速度，设备坐标系"), "Vec3Frames", Units.RADIAN_PER_SECOND, "50 Hz", PrivacyClass.RAW, CORE),
        StreamDescriptor(CoreIds.STREAM_STEPS, t("Step counter", "Schrittzähler", "计步器"), t("Cumulative steps since boot", "Kumulierte Schritte seit dem Start", "自开机以来的累计步数"), "StepSample", Units.STEPS, "on change", PrivacyClass.RAW, CORE),
        StreamDescriptor(CoreIds.STREAM_FEATURES, t("Window features", "Fenstermerkmale", "窗口特征"), t("Feature vector per window", "Merkmalsvektor pro Fenster", "每个窗口的特征向量"), "FeatureWindow", null, "every 1.28 s", PrivacyClass.RAW, CORE),
        StreamDescriptor(CoreIds.STREAM_PROBABILITIES, t("Class probabilities", "Klassenwahrscheinlichkeiten", "类别概率"), t("Raw classifier output per window", "Rohe Klassifikatorausgabe pro Fenster", "每个窗口的分类器原始输出"), "ClassProbabilities", null, "every 1.28 s", PrivacyClass.RAW, CORE),
    )

    fun registerInto(catalog: DataCatalog) = catalog.register(CORE, metrics, states, events, streams)
}
