package com.yusuaois.stillalive.feature.sedentary

import com.yusuaois.stillalive.core.model.data.ExportPolicy
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.data.FieldSpec
import com.yusuaois.stillalive.core.model.data.FieldType
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.Resolution
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.data.StateValue
import com.yusuaois.stillalive.core.model.data.TimeMask
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.data.ValueType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.pluginapi.DataScope
import com.yusuaois.stillalive.core.pluginapi.PluginKind
import com.yusuaois.stillalive.core.pluginapi.PluginManifest
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Manifest of the sedentary plugin: its metrics, bout state, events, widgets, settings and reminder category. */
object SedentaryManifest {
    val ID = PluginId("sedentary")
    private fun t(en: String, de: String, zh: String) = LocalizedText.of(en, de, zh)

    private fun metric(
        id: MetricId, name: LocalizedText, description: LocalizedText, unit: String, type: ValueType,
        aggregations: Set<Aggregation>, default: Aggregation, resolution: Resolution, source: MetricSource,
    ) = MetricDescriptor(id, name, description, unit, type, aggregations, default, resolution, source, ID)

    private val posture = SedentaryIds.POSTURE
    private val bout = SedentaryIds.BOUT
    private val classified = setOf(Posture.SEDENTARY.name, Posture.STANDING.name, Posture.ACTIVE.name)

    val metrics = listOf(
        metric(
            SedentaryIds.CURRENT_BOUT, t("Current sitting bout", "Aktuelle Sitzphase", "当前久坐时段"),
            t(
                "Sitting since the last break (standing or walking for at least a minute); shorter interruptions do not end it. 0 if none",
                "Sitzen seit der letzten Pause (mindestens eine Minute stehen oder gehen); kürzere Unterbrechungen beenden sie nicht. 0, wenn keine",
                "自上次休息（站立或走动至少一分钟）以来坐着的时间；更短的中断不会结束它。没有时为 0",
            ),
            Units.MILLISECOND, ValueType.DURATION, setOf(Aggregation.LAST), Aggregation.LAST, Resolution.Exact, MetricSource.OpenSegmentAge(bout, setOf("BOUT")),
        ),
        metric(
            SedentaryIds.SITTING_TIME, t("Sitting time", "Sitzzeit", "坐着的时间"), t("Sitting, reclining or lying while awake", "Sitzen, Zurücklehnen oder Liegen im Wachzeitraum", "清醒时坐着、斜靠或躺着"),
            Units.MILLISECOND, ValueType.DURATION, setOf(Aggregation.SUM), Aggregation.SUM, Resolution.Exact,
            MetricSource.TimeInState(posture, setOf(Posture.SEDENTARY.name), TimeMask.AWAKE),
        ).copy(export = ExportPolicy.bucket("sedentaryMin")),
        metric(
            SedentaryIds.STANDING_TIME, t("Standing time", "Stehzeit", "站着的时间"), t("Standing while awake", "Stehen im Wachzeitraum", "清醒时站着"),
            Units.MILLISECOND, ValueType.DURATION, setOf(Aggregation.SUM), Aggregation.SUM, Resolution.Exact,
            MetricSource.TimeInState(posture, setOf(Posture.STANDING.name), TimeMask.AWAKE),
        ),
        metric(
            SedentaryIds.ACTIVE_TIME, t("Active time", "Aktive Zeit", "活动时间"), t("Walking or climbing stairs while awake", "Gehen oder Treppensteigen im Wachzeitraum", "清醒时走路或爬楼梯"),
            Units.MILLISECOND, ValueType.DURATION, setOf(Aggregation.SUM), Aggregation.SUM, Resolution.Exact,
            MetricSource.TimeInState(posture, setOf(Posture.ACTIVE.name), TimeMask.AWAKE),
        ),
        metric(
            SedentaryIds.LONGEST_BOUT, t("Longest sitting bout", "Längste Sitzphase", "最长久坐时段"), t("Longest bout, attributed by its end", "Längste Sitzphase, nach ihrem Ende zugeordnet", "最长的久坐时段，按结束时间归属"),
            Units.MILLISECOND, ValueType.DURATION, setOf(Aggregation.MAX, Aggregation.AVG, Aggregation.COUNT, Aggregation.SUM, Aggregation.MIN), Aggregation.MAX,
            Resolution.PerEvent, MetricSource.SegmentDurations(bout, setOf("BOUT")),
        ),
        metric(
            SedentaryIds.LONG_BOUTS, t("Long sitting bouts", "Lange Sitzphasen", "长时间久坐"), t("Bouts of at least 30 minutes", "Sitzphasen von mindestens 30 Minuten", "至少 30 分钟的久坐时段"),
            Units.COUNT, ValueType.COUNTER, setOf(Aggregation.COUNT), Aggregation.COUNT, Resolution.PerEvent,
            MetricSource.SegmentDurations(bout, setOf("BOUT"), minDurationMs = SedentaryDefaults.LONG_BOUT.inWholeMilliseconds),
        ),
        metric(
            SedentaryIds.BREAKS, t("Breaks", "Pausen", "休息次数"), t("Interruptions of sitting bouts", "Unterbrechungen von Sitzphasen", "久坐时段的中断"),
            Units.COUNT, ValueType.COUNTER, setOf(Aggregation.SUM), Aggregation.SUM, Resolution.PerEvent, MetricSource.EventCount(EventFilter(SedentaryIds.BREAK.value)),
        ),
        metric(
            SedentaryIds.RATIO, t("Sedentary share", "Sitzanteil", "久坐占比"), t("Sedentary share of classified awake time", "Sitzanteil an der erkannten Wachzeit", "已识别的清醒时间中久坐所占的比例"),
            Units.RATIO, ValueType.RATIO, setOf(Aggregation.AVG), Aggregation.AVG, Resolution.Exact,
            MetricSource.TimeShare(posture, setOf(Posture.SEDENTARY.name), classified, TimeMask.AWAKE),
        ),
        metric(
            SedentaryIds.COMPLIANCE, t("Reminders followed", "Befolgte Erinnerungen", "遵循的提醒"), t("Share of sitting reminders followed by a break within 5 min", "Anteil der Sitz-Erinnerungen mit einer Pause innerhalb von 5 Min.", "久坐提醒后 5 分钟内休息了的比例"),
            Units.RATIO, ValueType.RATIO, setOf(Aggregation.AVG), Aggregation.AVG, Resolution.PerEvent,
            MetricSource.EventRatio(
                EventFilter(SedentaryIds.COMPLIED.value),
                EventFilter("core.reminder.fired", mapOf("pluginId" to JsonPrimitive(ID.value))),
            ),
        ),
        metric(
            SedentaryIds.THRESHOLD, t("Reminder threshold", "Erinnerungsschwelle", "提醒阈值"), t("Current setting: remind after sitting for", "Aktuelle Einstellung: erinnern nach", "当前设置：坐了多久后提醒"),
            Units.MILLISECOND, ValueType.DURATION, setOf(Aggregation.LAST), Aggregation.LAST, Resolution.PerEvent, MetricSource.Points,
        ),
    )

    private fun field(name: String, type: FieldType, unit: String? = null) = FieldSpec(name, type, unit)

    val manifest = PluginManifest(
        id = ID,
        displayName = t("Sedentary reminder", "Sitz-Erinnerung", "久坐提醒"),
        version = "1.0.0",
        description = t(
            "Measures sitting bouts and reminds you to stand up after long sitting. Not medical advice.",
            "Misst Sitzphasen und erinnert dich nach langem Sitzen ans Aufstehen. Keine medizinische Empfehlung.",
            "测量久坐时段，久坐后提醒你站起来。不是医疗建议。",
        ),
        kind = PluginKind.BUILT_IN,
        optionalCapabilities = setOf(Capability.NOTIFICATIONS, Capability.BACKGROUND_SENSING),
        dataAccess = setOf(DataScope("core.activity.*")),
        metrics = metrics,
        states = listOf(
            StateDescriptor(bout, t("Sitting bout", "Sitzphase", "久坐时段"), t("Open while a sitting bout lasts", "Offen, solange eine Sitzphase dauert", "久坐时段持续期间保持开启"), listOf(StateValue("BOUT", t("Sitting bout", "Sitzphase", "久坐时段"))), owner = ID),
        ),
        events = listOf(
            EventDescriptor(SedentaryIds.BOUT_STARTED, t("Sitting bout started", "Sitzphase begonnen", "久坐时段开始"), t("A sitting bout began", "Eine Sitzphase hat begonnen", "开始了一个久坐时段"), listOf(field("boutStart", FieldType.LONG, Units.EPOCH_MILLISECOND)), ID),
            EventDescriptor(
                SedentaryIds.BREAK, t("Break", "Pause", "休息"), t("A sitting bout ended with a break", "Eine Sitzphase endete mit einer Pause", "一个久坐时段以休息结束"),
                listOf(field("boutStart", FieldType.LONG, Units.EPOCH_MILLISECOND), field("boutDurationMs", FieldType.LONG, Units.MILLISECOND), field("breakStart", FieldType.LONG, Units.EPOCH_MILLISECOND)), ID,
            ),
            EventDescriptor(
                SedentaryIds.COMPLIED, t("Reminder followed", "Erinnerung befolgt", "已遵循提醒"), t("A break began within 5 min after a sitting reminder", "Eine Pause begann innerhalb von 5 Min. nach einer Sitz-Erinnerung", "久坐提醒后 5 分钟内开始了休息"),
                listOf(field("reminderId", FieldType.STRING), field("latencyMs", FieldType.LONG, Units.MILLISECOND)), ID,
            ),
        ),
        defaultWidgets = defaultWidgets(),
        settings = SedentarySettings.schema,
        reminderCategories = listOf(
            ReminderCategory(SedentaryIds.CATEGORY, t("Sitting breaks", "Sitzpausen", "久坐休息"), t("Reminders to stand up after long sitting", "Erinnerungen ans Aufstehen nach langem Sitzen", "久坐后提醒你站起来")),
        ),
    )

    private fun query(metric: MetricId, range: String, agg: String, bucket: String? = null): JsonObject = buildJsonObject {
        put("metric", metric.value)
        put("range", range)
        bucket?.let { put("bucket", it) }
        put("agg", agg)
    }

    private fun defaultWidgets() = listOf(
        WidgetSpec(
            id = "sedentary-bout", preset = "progress", title = t("Sitting since last break", "Sitzen seit der letzten Pause", "自上次休息以来坐着"),
            bindings = buildJsonObject {
                put("value", query(SedentaryIds.CURRENT_BOUT, "today", "last"))
                put("goal", query(SedentaryIds.THRESHOLD, "last:30d", "last"))
            },
            options = buildJsonObject {
                put("unit", "min")
                put("better", "lower")
            },
        ),
        WidgetSpec(
            id = "sitting-today", preset = "kpi", title = t("Sitting today", "Sitzzeit heute", "今天坐着的时间"),
            bindings = buildJsonObject { put("value", query(SedentaryIds.SITTING_TIME, "today", "sum")) },
            options = buildJsonObject {
                put("compareTo", "yesterday")
                put("better", "lower")
            },
        ),
        WidgetSpec(
            id = "active-today", preset = "kpi", title = t("Active today", "Heute aktiv", "今天的活动时间"),
            bindings = buildJsonObject { put("value", query(SedentaryIds.ACTIVE_TIME, "today", "sum")) },
            options = buildJsonObject {
                put("compareTo", "yesterday")
                put("better", "higher")
            },
        ),
        WidgetSpec(
            id = "sitting-week", preset = "bar", title = t("Sitting per day", "Sitzzeit pro Tag", "每天坐着的时间"),
            bindings = buildJsonObject { put("series", query(SedentaryIds.SITTING_TIME, "days:7", "sum", bucket = "day")) },
            options = buildJsonObject { put("unit", "h") },
            span = 2,
        ),
    )
}
