package com.yusuaois.stillalive.feature.activity

import com.yusuaois.stillalive.core.model.data.ExportPolicy
import com.yusuaois.stillalive.core.model.data.Aggregation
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
import com.yusuaois.stillalive.core.pluginapi.DataScope
import com.yusuaois.stillalive.core.pluginapi.PluginKind
import com.yusuaois.stillalive.core.pluginapi.PluginManifest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Manifest of the activity plugin: its states, metrics, default widgets and settings. */
object ActivityManifest {
    val ID = PluginId("activity")
    private fun t(en: String, de: String, zh: String) = LocalizedText.of(en, de, zh)

    val states = listOf(
        StateDescriptor(
            ActivityIds.MOTION, t("Walking or still", "Gehen oder inaktiv", "行走或静止"),
            t("WALKING while at least 20 steps lie in the last 60 s, else STILL; none while sensing is off", "GEHEN, solange in den letzten 60 s mindestens 20 Schritte liegen, sonst INAKTIV", "最近 60 秒内至少有 20 步时为“行走”，否则为“静止”；检测关闭时无值"),
            listOf(StateValue(Motion.WALKING.name, t("Walking", "Gehen", "行走")), StateValue(Motion.STILL.name, t("Still", "Inaktiv", "静止"), colorHint = "neutral")),
            owner = ID,
        ),
        StateDescriptor(
            ActivityIds.INTENSITY, t("Activity index", "Aktivitätsindex", "活动指数"),
            t("Steps of the last 30 min: < 500 low, 500–1 499 medium, ≥ 1 500 high", "Schritte der letzten 30 min: < 500 niedrig, 500–1 499 mittel, ≥ 1 500 hoch", "最近 30 分钟的步数：< 500 为低，500–1 499 为中，≥ 1 500 为高"),
            listOf(
                StateValue(Intensity.LOW.name, t("Low", "Niedrig", "低"), colorHint = "neutral"),
                StateValue(Intensity.MEDIUM.name, t("Medium", "Mittel", "中")),
                StateValue(Intensity.HIGH.name, t("High", "Hoch", "高")),
            ),
            owner = ID,
        ),
    )

    val metrics = listOf(
        MetricDescriptor(
            ActivityIds.RECENT_STEPS, t("Steps in the last 30 min", "Schritte der letzten 30 min", "最近 30 分钟步数"),
            t("The activity index as a number: steps of the last 30 min, refreshed every minute while there are any", "Der Aktivitätsindex als Zahl: Schritte der letzten 30 min", "以数字表示的活动指数：最近 30 分钟的步数，有步数时每分钟更新"),
            Units.STEPS, ValueType.GAUGE, setOf(Aggregation.LAST, Aggregation.MAX, Aggregation.AVG), Aggregation.LAST,
            Resolution.Sampled(ActivityDefaults.INTENSITY_REFRESH.inWholeMilliseconds), MetricSource.Points, ID,
        ),
        MetricDescriptor(
            ActivityIds.WALKING_TIME, t("Walking time", "Gehzeit", "行走时间"), t("Time in the state WALKING", "Zeit im Zustand GEHEN", "处于“行走”状态的时间"),
            Units.MILLISECOND, ValueType.DURATION, setOf(Aggregation.SUM), Aggregation.SUM, Resolution.Exact,
            MetricSource.TimeInState(ActivityIds.MOTION, setOf(Motion.WALKING.name)), ID,
            export = ExportPolicy.bucket("walkingMin"),
        ),
    )

    val manifest = PluginManifest(
        id = ID,
        displayName = t("Activity", "Aktivität", "活动"),
        version = "1.0.0",
        description = t(
            "Steps, walking or still, and an activity index from the steps of the last 30 minutes.",
            "Schritte, Gehen oder inaktiv und ein Aktivitätsindex aus den Schritten der letzten 30 Minuten.",
            "步数、行走或静止，以及根据最近 30 分钟步数得出的活动指数。",
        ),
        kind = PluginKind.BUILT_IN,
        dataAccess = setOf(DataScope("core.activity.*"), DataScope("core.sensing.*")),
        metrics = metrics,
        states = states,
        defaultWidgets = listOf(
            WidgetSpec(
                id = "activity-steps-today", preset = "kpi", title = t("Steps today", "Schritte heute", "今天的步数"),
                bindings = buildJsonObject { put("value", metric(ActivityIds.STEPS.value, "today", agg = "sum")) },
                options = buildJsonObject {
                    put("compareTo", "yesterday")
                    put("better", "higher")
                },
            ),
            WidgetSpec(
                id = "activity-motion", preset = "status", title = t("Walking or still", "Gehen oder inaktiv", "行走或静止"),
                bindings = buildJsonObject { put("value", buildJsonObject { put("state", ActivityIds.MOTION.value) }) },
            ),
            WidgetSpec(
                id = "activity-intensity", preset = "status", title = t("Activity index (30 min)", "Aktivitätsindex (30 min)", "活动指数（30 分钟）"),
                bindings = buildJsonObject { put("value", buildJsonObject { put("state", ActivityIds.INTENSITY.value) }) },
            ),
            WidgetSpec(
                id = "activity-steps-trend", preset = "bar", title = t("Steps per 30 minutes", "Schritte pro 30 Minuten", "每 30 分钟步数"), span = 2, page = WidgetSpec.ACTIVITY,
                bindings = buildJsonObject { put("series", metric(ActivityIds.STEPS.value, "today", bucket = "half_hour", agg = "sum")) },
                options = buildJsonObject { put("movingAverage", 4) },
            ),
            WidgetSpec(
                id = "activity-steps-day", preset = "kpi", title = t("Steps today", "Schritte heute", "今天的步数"), page = WidgetSpec.ACTIVITY,
                bindings = buildJsonObject { put("value", metric(ActivityIds.STEPS.value, "today", agg = "sum")) },
                options = buildJsonObject {
                    put("compareTo", "last_week")
                    put("better", "higher")
                },
            ),
            WidgetSpec(
                id = "activity-recent-steps", preset = "kpi", title = t("Steps in the last 30 min", "Schritte der letzten 30 min", "最近 30 分钟步数"), page = WidgetSpec.ACTIVITY,
                bindings = buildJsonObject { put("value", metric(ActivityIds.RECENT_STEPS.value, "today", agg = "last")) },
            ),
            WidgetSpec(
                id = "activity-class-today", preset = "timeline", title = t("Recognised activity today", "Erkannte Aktivität heute", "今天识别到的活动"), span = 2, page = WidgetSpec.ACTIVITY,
                bindings = buildJsonObject { put("value", buildJsonObject { put("state", "core.activity.class") }) },
            ),
            WidgetSpec(
                id = "activity-intensity-today", preset = "timeline", title = t("Activity index today", "Aktivitätsindex heute", "今天的活动指数"), span = 2, page = WidgetSpec.ACTIVITY,
                bindings = buildJsonObject { put("value", buildJsonObject { put("state", ActivityIds.INTENSITY.value) }) },
            ),
            WidgetSpec(
                id = "activity-motion-today", preset = "timeline", title = t("Walking today", "Gehen heute", "今天的行走"), span = 2, page = WidgetSpec.ACTIVITY,
                bindings = buildJsonObject { put("value", buildJsonObject { put("state", ActivityIds.MOTION.value) }) },
            ),
            WidgetSpec(
                id = "activity-walking-time", preset = "kpi", title = t("Walking time today", "Gehzeit heute", "今天的行走时间"), page = WidgetSpec.ACTIVITY,
                bindings = buildJsonObject { put("value", metric(ActivityIds.WALKING_TIME.value, "today", agg = "sum")) },
                options = buildJsonObject { put("unit", "min") },
            ),
            WidgetSpec(
                id = "activity-steps-week", preset = "bar", title = t("Steps, last 7 days", "Schritte, letzte 7 Tage", "步数，最近 7 天"), span = 2, page = WidgetSpec.STATISTICS,
                bindings = buildJsonObject { put("series", metric(ActivityIds.STEPS.value, "days:7", bucket = "day", agg = "sum")) },
                options = buildJsonObject { put("averageLine", true) },
            ),
        ),
        settings = ActivitySettings.schema,
    )

    private fun metric(id: String, range: String, bucket: String? = null, agg: String? = null): JsonObject = buildJsonObject {
        put("metric", id)
        put("range", range)
        bucket?.let { put("bucket", it) }
        agg?.let { put("agg", it) }
    }
}
