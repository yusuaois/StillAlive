package com.yusuaois.stillalive.feature.hydration

import com.yusuaois.stillalive.core.model.data.ExportPolicy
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
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.data.ValueType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.pluginapi.ActionDescriptor
import com.yusuaois.stillalive.core.pluginapi.DataScope
import com.yusuaois.stillalive.core.pluginapi.PluginKind
import com.yusuaois.stillalive.core.pluginapi.PluginManifest
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration.Companion.minutes

/** Manifest of the hydration plugin: its metrics, states, events, actions, widgets, settings and reminder category. */
object HydrationManifest {
    val ID = PluginId("hydration")
    private fun t(en: String, de: String, zh: String) = LocalizedText.of(en, de, zh)
    private val sampled = Resolution.Sampled(HydrationDefaults.RECALCULATION.inWholeMilliseconds)

    private fun points(id: MetricId, name: LocalizedText, description: LocalizedText, unit: String, type: ValueType, aggregations: Set<Aggregation>) =
        MetricDescriptor(id, name, description, unit, type, aggregations, Aggregation.LAST, sampled, MetricSource.Points, ID)

    val metrics = listOf(
        MetricDescriptor(
            HydrationIds.INTAKE, t("Drunk", "Getrunken", "已喝"), t("Volume drunk; COUNT = number of drinks", "Getrunkene Menge; COUNT = Anzahl der Getränke", "喝水量；COUNT = 喝水次数"),
            Units.MILLILITRE, ValueType.COUNTER, setOf(Aggregation.SUM, Aggregation.COUNT, Aggregation.AVG, Aggregation.MAX, Aggregation.LAST), Aggregation.SUM,
            Resolution.PerEvent, MetricSource.EventField(EventFilter(HydrationIds.INTAKE_EVENT.value), "ml"), ID,
            export = ExportPolicy.bucket("intakeMl"),
        ),
        points(HydrationIds.GOAL, t("Daily goal", "Tagesziel", "每日目标"), t("The daily drinking goal from the settings", "Das tägliche Trinkziel aus den Einstellungen", "设置中的每日喝水目标"), Units.MILLILITRE, ValueType.GAUGE, setOf(Aggregation.LAST)),
        MetricDescriptor(
            HydrationIds.PROGRESS, t("Goal reached", "Ziel erreicht", "目标完成度"),
            t("Drunk in the range ÷ the daily goal valid then", "Im Zeitraum getrunken ÷ das damals gültige Tagesziel", "时间范围内的喝水量 ÷ 当时有效的每日目标"),
            Units.RATIO, ValueType.RATIO, setOf(Aggregation.LAST), Aggregation.LAST, Resolution.Exact, MetricSource.Custom, ID,
            export = ExportPolicy.day("goalCompletion"),
        ),
        points(HydrationIds.EXPECTED, t("Expected so far", "Bisher erwartet", "目前应喝"), t("Smart mode: planned cumulative intake E(t)", "Smart: geplante bisherige Trinkmenge E(t)", "智能模式：计划的累计喝水量 E(t)"), Units.MILLILITRE, ValueType.GAUGE, setOf(Aggregation.LAST)),
        points(
            HydrationIds.DEFICIT, t("Behind plan", "Rückstand", "落后计划"), t("Expected minus drunk; negative = ahead of plan", "Erwartet minus getrunken; negativ = vor dem Plan", "应喝减已喝；负数 = 超前于计划"),
            Units.MILLILITRE, ValueType.GAUGE, setOf(Aggregation.LAST, Aggregation.MIN, Aggregation.MAX, Aggregation.AVG),
        ),
        points(
            HydrationIds.ACTIVITY_EXTRA, t("Suggested extra for activity", "Empfohlenes Extra für Aktivität", "因活动建议多喝"),
            t("Extra ml suggested for today's steps; not part of the goal or the completion rate", "Für die heutigen Schritte empfohlene Extra-Menge; nicht Teil des Ziels", "根据今天步数建议多喝的毫升数；不计入目标和完成度"),
            Units.MILLILITRE, ValueType.GAUGE, setOf(Aggregation.LAST),
        ),
        points(
            HydrationIds.NEXT_REMINDER, t("Next drink reminder", "Nächste Trink-Erinnerung", "下次喝水提醒"), t("Planned time of the next drink reminder or follow-up; 0 = none", "Geplante Zeit der nächsten Trink-Erinnerung; 0 = keine", "下次喝水提醒或跟进提醒的计划时间；0 = 无"),
            Units.EPOCH_MILLISECOND, ValueType.TIMESTAMP, setOf(Aggregation.LAST),
        ),
        MetricDescriptor(
            HydrationIds.ROUNDS, t("Reminder rounds", "Erinnerungsrunden", "提醒轮次"),
            t("Rounds started (first reminders shown; follow-ups are not counted)", "Begonnene Runden (gezeigte erste Erinnerungen; Nachfragen zählen nicht)", "已开始的轮次（已显示的首次提醒；跟进提醒不计）"),
            Units.COUNT, ValueType.COUNTER, setOf(Aggregation.SUM), Aggregation.SUM, Resolution.PerEvent,
            MetricSource.EventCount(EventFilter(HydrationIds.ROUND_STARTED.value)), ID,
            export = ExportPolicy.bucket("rounds"),
        ),
        MetricDescriptor(
            HydrationIds.ROUNDS_RESPONDED, t("Answered rounds", "Beantwortete Runden", "有回应的轮次"),
            t(
                "Rounds that ended with a drink within the response window, counted when they end (for export)",
                "Runden, die mit einem Getränk im Antwortfenster endeten, gezählt bei ihrem Ende (für den Export)",
                "在回应时限内以喝水结束的轮次，在结束时计数（用于导出）",
            ),
            Units.COUNT, ValueType.COUNTER, setOf(Aggregation.SUM), Aggregation.SUM, Resolution.PerEvent, MetricSource.Custom, ID,
            export = ExportPolicy.bucket("roundsResponded"),
        ),
        MetricDescriptor(
            HydrationIds.RESPONSE_RATE, t("Reminder response rate", "Reaktionsrate", "提醒回应率"),
            t(
                "Rounds started in the range with a drink within 30 min of the first reminder ÷ rounds started",
                "Runden mit einem Getränk binnen 30 min nach der ersten Erinnerung ÷ begonnene Runden",
                "时间范围内开始的、首次提醒后 30 分钟内喝了水的轮次 ÷ 开始的轮次",
            ),
            Units.RATIO, ValueType.RATIO, setOf(Aggregation.AVG), Aggregation.AVG, Resolution.Exact, MetricSource.Custom, ID,
        ),
    )

    val states = listOf(
        StateDescriptor(
            HydrationIds.REMINDER_REASON, t("Reminder status", "Erinnerungsstatus", "提醒状态"),
            t("What the next drink reminder waits for (Hydration page)", "Worauf die nächste Trink-Erinnerung wartet", "下次喝水提醒在等待什么（喝水页面）"),
            listOf(
                StateValue(ReminderReason.STANDARD_INTERVAL.name, t("Standard: a fixed time after your last drink", "Standard: feste Zeit nach dem letzten Getränk", "标准：上次喝水后固定时间提醒")),
                StateValue(ReminderReason.SMART_DEFICIT.name, t("Smart: when about a glass is missing", "Smart: wenn etwa ein Glas fehlt", "智能：大约差一杯水时提醒")),
                StateValue(ReminderReason.SMART_ACTIVE.name, t("Smart: active in the last 30 min — earlier", "Smart: aktiv in den letzten 30 min – früher", "智能：最近 30 分钟有活动——提前提醒")),
                StateValue(ReminderReason.SMART_MAX_GAP.name, t("Smart: long since your last drink", "Smart: lange kein Getränk", "智能：距上次喝水已很久")),
                StateValue(ReminderReason.SMART_CATCH_UP.name, t("Smart: far behind plan — catching up", "Smart: weit hinter dem Plan – aufholen", "智能：远落后于计划——正在追赶")),
                StateValue(ReminderReason.WAITING.name, t("Reminder shown — waiting for your answer", "Erinnerung gezeigt – wartet auf Antwort", "提醒已显示——等待你的回应")),
                StateValue(ReminderReason.FOLLOW_UP.name, t("One follow-up in this round", "Eine Nachfrage in dieser Runde", "本轮有一次跟进提醒")),
                StateValue(ReminderReason.HELD_BACK.name, t("Held back (do not disturb or notification limits)", "Zurückgehalten (Nicht stören oder Limits)", "暂缓（免打扰或通知上限）"), colorHint = "neutral"),
                StateValue(ReminderReason.OUTSIDE_AWAKE.name, t("No reminders until your awake time", "Keine Erinnerungen bis zur Wachzeit", "到清醒时段之前不提醒"), colorHint = "neutral"),
                *AdaptiveTiming.MAX_WAIT_CHOICES.map { m ->
                    StateValue(
                        ReminderReason.waitingFor(m.minutes).name,
                        t("Waiting until you get up or unlock (max. $m min)", "Wartet auf Aufstehen/Entsperren (max. $m Min.)", "等待你起身或解锁（最多 $m 分钟）"),
                    )
                }.toTypedArray(),
            ),
            owner = ID,
        ),
    )

    private val roundFields = listOf(FieldSpec("roundStart", FieldType.LONG, Units.EPOCH_MILLISECOND))

    private val situationField = FieldSpec(
        "situation", FieldType.ENUM, enumValues = AdaptiveTiming.SITUATIONS.map { it.key },
        enumLabels = AdaptiveTiming.SITUATIONS.associate { it.key to it.label },
    )
    private val armField = FieldSpec(
        "arm", FieldType.ENUM, enumValues = AdaptiveTiming.Arm.entries.map { it.name },
        enumLabels = AdaptiveTiming.Arm.entries.associate { it.name to it.label },
    )

    private val modeField = FieldSpec("mode", FieldType.ENUM, required = false, enumValues = AdaptiveTiming.Mode.entries.map { it.id })

    val events = listOf(
        EventDescriptor(
            HydrationIds.INTAKE_EVENT, t("Drink", "Getränk", "喝水"), t("A drink was recorded; it can be corrected or deleted", "Ein Getränk wurde eingetragen; korrigierbar", "记录了一次喝水；可以更正或删除"),
            listOf(FieldSpec("ml", FieldType.INT, Units.MILLILITRE), FieldSpec("source", FieldType.ENUM, enumValues = IntakeSource.entries.map { it.name })),
            ID,
        ),
        EventDescriptor(
            HydrationIds.ROUND_STARTED, t("Reminder round started", "Erinnerungsrunde begonnen", "提醒轮次开始"), t("The first reminder of a round was shown", "Die erste Erinnerung einer Runde wurde gezeigt", "显示了一轮的首次提醒"),
            listOf(
                FieldSpec("mode", FieldType.ENUM, enumValues = ReminderMode.entries.map { it.name }),
                FieldSpec("reason", FieldType.ENUM, enumValues = ReminderReason.entries.map { it.name }),
            ),
            ID,
        ),
        EventDescriptor(
            HydrationIds.ROUND_FOLLOW_UP, t("Follow-up reminder", "Nachfrage", "跟进提醒"), t("The round's one follow-up was shown", "Die eine Nachfrage der Runde wurde gezeigt", "显示了本轮唯一的一次跟进提醒"),
            roundFields + FieldSpec("cause", FieldType.ENUM, enumValues = listOf("no_response", "later")),
            ID,
        ),
        EventDescriptor(
            HydrationIds.ROUND_ENDED, t("Reminder round ended", "Erinnerungsrunde beendet", "提醒轮次结束"),
            t("How the round ended: logged, ignored, dismissed, no response or interrupted", "Wie die Runde endete", "本轮如何结束：已记录、已忽略、被划掉、无回应或被中断"),
            roundFields + listOf(
                FieldSpec("reason", FieldType.ENUM, enumValues = RoundEnd.entries.map { it.id }),
                FieldSpec("followUp", FieldType.BOOL),
                FieldSpec("responseMs", FieldType.LONG, Units.MILLISECOND, required = false),
            ),
            ID,
        ),
        EventDescriptor(
            HydrationIds.TIMING_DECISION, t("Timing decision", "Zeitpunkt-Entscheidung", "时机决策"),
            t(
                "Adaptive timing: a reminder was due — the situation, the way chosen and the sampled response rates",
                "Lernender Zeitpunkt: eine Erinnerung war fällig – die Situation, die gewählte Art und die gezogenen Reaktionsraten",
                "自适应时机：一条提醒到期——当时的情境、选择的方式和抽样的回应率",
            ),
            listOf(
                situationField, armField,
                FieldSpec("period", FieldType.ENUM, enumValues = AdaptiveTiming.Period.entries.map { it.name }),
                FieldSpec("sampleNow", FieldType.DOUBLE, required = false), FieldSpec("sampleWait", FieldType.DOUBLE, required = false),
                FieldSpec("maxWaitMs", FieldType.LONG, Units.MILLISECOND), FieldSpec("deadline", FieldType.LONG, Units.EPOCH_MILLISECOND),
                modeField,
            ),
            ID,
        ),
        EventDescriptor(
            HydrationIds.TIMING_OUTCOME, t("Timing result", "Zeitpunkt-Ergebnis", "时机结果"),
            t(
                "Adaptive timing: the round of a decision is over — answered = a drink within the response window",
                "Lernender Zeitpunkt: die Runde einer Entscheidung ist vorbei – beantwortet = ein Getränk im Antwortfenster",
                "自适应时机：一次决策所在的轮次已结束——有回应 = 在回应时限内喝了水",
            ),
            roundFields + listOf(
                situationField, armField,
                FieldSpec("moment", FieldType.ENUM, enumValues = AdaptiveTiming.Moment.entries.map { it.id }),
                FieldSpec("waitedMs", FieldType.LONG, Units.MILLISECOND), FieldSpec("answered", FieldType.INT), modeField,
            ),
            ID,
        ),
        EventDescriptor(
            HydrationIds.TIMING_GUARD, t("Timing guard", "Zeitpunkt-Schutz", "时机保护"),
            t(
                "Adaptive timing did clearly worse than sending at once: every reminder is sent at once until 'until', then it tries again",
                "Der lernende Zeitpunkt war deutlich schlechter als sofort senden: bis 'until' kommt jede Erinnerung sofort, danach neuer Versuch",
                "自适应时机明显不如立即发送：在 'until' 之前每条提醒都立即发送，之后再重新尝试",
            ),
            listOf(
                FieldSpec("rounds", FieldType.INT), FieldSpec("answered", FieldType.DOUBLE, Units.RATIO),
                FieldSpec("expectedNow", FieldType.DOUBLE, Units.RATIO), FieldSpec("until", FieldType.LONG, Units.EPOCH_MILLISECOND),
            ),
            ID,
        ),
    )

    val manifest = PluginManifest(
        id = ID,
        displayName = t("Hydration reminder", "Trink-Erinnerung", "喝水提醒"),
        version = "2.0.0",
        description = t(
            "Drink reminders in rounds (log / later / ignore, at most one follow-up), Standard or Smart timing, your own goal. Not medical advice.",
            "Trink-Erinnerungen in Runden (Eintragen / Später / Ignorieren, höchstens eine Nachfrage), Standard oder Smart, eigenes Ziel. Keine medizinische Empfehlung.",
            "按轮次提醒喝水（记录 / 稍后 / 忽略，最多一次跟进），标准或智能时机，自定目标。不是医疗建议。",
        ),
        kind = PluginKind.BUILT_IN,
        optionalCapabilities = setOf(Capability.NOTIFICATIONS),
        dataAccess = setOf(DataScope("core.activity.*"), DataScope("core.reminder.*"), DataScope(HydrationIds.SCREEN.value)),
        metrics = metrics,
        states = states,
        events = events,
        defaultWidgets = listOf(
            WidgetSpec(
                id = "hydration-progress", preset = "progress", title = t("Drunk today", "Heute getrunken", "今天已喝"),
                bindings = buildJsonObject {
                    put("value", query(HydrationIds.INTAKE, "today", agg = "sum"))
                    put("goal", query(HydrationIds.GOAL, "today", agg = "last"))
                },
                options = buildJsonObject {
                    put("unit", "ml")
                    put("better", "higher")
                },
            ),
            quickAddWidget(HydrationConfig()),
            WidgetSpec(
                id = "hydration-status", preset = "status", title = t("Reminder status", "Erinnerungsstatus", "提醒状态"), span = 2, page = WidgetSpec.HYDRATION,
                bindings = buildJsonObject { put("value", buildJsonObject { put("state", HydrationIds.REMINDER_REASON.value) }) },
            ),
            WidgetSpec(
                id = "hydration-next", preset = "countdown", title = t("Next drink reminder", "Nächste Trink-Erinnerung", "下次喝水提醒"), page = WidgetSpec.HYDRATION,
                bindings = buildJsonObject { put("target", query(HydrationIds.NEXT_REMINDER, "today", agg = "last")) },
            ),
            WidgetSpec(
                id = "hydration-deficit", preset = "kpi", title = t("Behind plan (Smart)", "Rückstand (Smart)", "落后计划（智能）"), page = WidgetSpec.HYDRATION,
                bindings = buildJsonObject { put("value", query(HydrationIds.DEFICIT, "today", agg = "last")) },
                options = buildJsonObject { put("better", "lower") },
            ),
            WidgetSpec(
                id = "hydration-records", preset = "list", title = t("Drinks today", "Getränke heute", "今天的喝水记录"), span = 2, page = WidgetSpec.HYDRATION,
                bindings = buildJsonObject {
                    put("events", buildJsonObject {
                        put("events", HydrationIds.INTAKE_EVENT.value)
                        put("range", "today")
                        put("limit", 30)
                    })
                },
                options = buildJsonObject {
                    put("editAction", HydrationIds.ACTION_EDIT)
                    put("editField", "ml")
                    put("deleteAction", HydrationIds.ACTION_DELETE)
                },
            ),
            WidgetSpec(
                id = "hydration-learned", preset = "pivot", span = 2, page = WidgetSpec.HYDRATION,
                title = t("What StillAlive learned: answered · rounds", "Was StillAlive gelernt hat: beantwortet · Runden", "StillAlive 学到了什么：有回应 · 轮次"),
                bindings = buildJsonObject {
                    put("events", buildJsonObject {
                        put("events", HydrationIds.TIMING_OUTCOME.value)
                        put("range", "days:28")
                        put("limit", 2_000)
                    })
                },
                options = buildJsonObject {
                    put("rows", "situation")
                    put("columns", "arm")
                    put("value", "answered")
                },
            ),
            WidgetSpec(
                id = "hydration-extra", preset = "kpi", title = t("Suggested extra for activity", "Extra für Aktivität", "因活动建议多喝"), span = 2, page = WidgetSpec.HYDRATION,
                bindings = buildJsonObject { put("value", query(HydrationIds.ACTIVITY_EXTRA, "today", agg = "last")) },
            ),
            WidgetSpec(
                id = "hydration-rounds-today", preset = "kpi", title = t("Reminder rounds today", "Erinnerungsrunden heute", "今天的提醒轮次"), page = WidgetSpec.HYDRATION,
                bindings = buildJsonObject { put("value", query(HydrationIds.ROUNDS, "today", agg = "sum")) },
            ),
            WidgetSpec(
                id = "hydration-response-today", preset = "kpi", title = t("Response rate today", "Reaktionsrate heute", "今天的回应率"), page = WidgetSpec.HYDRATION,
                bindings = buildJsonObject { put("value", query(HydrationIds.RESPONSE_RATE, "today")) },
                options = buildJsonObject {
                    put("unit", "%")
                    put("better", "higher")
                },
            ),
            WidgetSpec(
                id = "hydration-steps-drinks", preset = "bar", title = t("Steps and drinks today", "Schritte und Getränke heute", "今天的步数和喝水"), span = 2, page = WidgetSpec.STATISTICS,
                bindings = buildJsonObject {
                    put("series", query(HydrationIds.STEPS, "today", bucket = "half_hour", agg = "sum"))
                    put("markers", buildJsonObject {
                        put("events", HydrationIds.INTAKE_EVENT.value)
                        put("range", "today")
                    })
                },
            ),
            WidgetSpec(
                id = "hydration-intake-week", preset = "bar", title = t("Drunk, last 7 days", "Getrunken, letzte 7 Tage", "喝水量，最近 7 天"), span = 2, page = WidgetSpec.STATISTICS,
                bindings = buildJsonObject { put("series", query(HydrationIds.INTAKE, "days:7", bucket = "day", agg = "sum")) },
                options = buildJsonObject {
                    put("unit", "ml")
                    put("averageLine", true)
                },
            ),
            WidgetSpec(
                id = "hydration-goal-week", preset = "bar", title = t("Goal reached, last 7 days", "Ziel erreicht, letzte 7 Tage", "目标完成度，最近 7 天"), span = 2, page = WidgetSpec.STATISTICS,
                bindings = buildJsonObject { put("series", query(HydrationIds.PROGRESS, "days:7", bucket = "day")) },
                options = buildJsonObject {
                    put("unit", "%")
                    put("averageLine", true)
                },
            ),
            WidgetSpec(
                id = "hydration-review", preset = "day_summary", title = t("Daily review", "Tagesrückblick", "每日回顾"), span = 2, page = WidgetSpec.STATISTICS,
                bindings = buildJsonObject {
                    putJsonArray("items") {
                        add(item(HydrationIds.STEPS, t("Steps", "Schritte", "步数"), agg = "sum"))
                        add(item(HydrationIds.INTAKE, t("Drunk", "Getrunken", "已喝"), agg = "sum", unit = "ml"))
                        add(item(HydrationIds.PROGRESS, t("Goal reached", "Ziel erreicht", "目标完成度"), unit = "%"))
                        add(item(HydrationIds.ROUNDS, t("Reminder rounds", "Erinnerungsrunden", "提醒轮次"), agg = "sum"))
                        add(item(HydrationIds.RESPONSE_RATE, t("Response rate (30 min)", "Reaktionsrate (30 min)", "回应率（30 分钟）"), unit = "%"))
                    }
                },
                options = buildJsonObject { put("day", -1) },
            ),
            WidgetSpec(
                id = "hydration-week-table", preset = "table", title = t("Last 7 days", "Letzte 7 Tage", "最近 7 天"), span = 2, page = WidgetSpec.STATISTICS,
                bindings = buildJsonObject {
                    putJsonArray("columns") {
                        add(column(HydrationIds.STEPS, t("Steps", "Schritte", "步数"), agg = "sum"))
                        add(column(HydrationIds.INTAKE, t("Drunk", "Getrunken", "已喝"), agg = "sum", unit = "ml"))
                        add(column(HydrationIds.PROGRESS, t("Goal", "Ziel", "目标"), unit = "%"))
                        add(column(HydrationIds.RESPONSE_RATE, t("Response", "Reaktion", "回应"), unit = "%"))
                    }
                },
                options = buildJsonObject { put("averageLine", true) },
            ),
        ),
        settings = HydrationSettings.schema,
        reminderCategories = listOf(
            ReminderCategory(HydrationIds.CATEGORY, t("Drink reminders", "Trink-Erinnerungen", "喝水提醒"), t("Reminders to drink, planned from your day", "Erinnerungen ans Trinken, aus deinem Tag geplant", "根据你一天的情况安排的喝水提醒")),
        ),
        actions = listOf(
            ActionDescriptor(HydrationIds.ACTION_INTAKE, t("Log a drink", "Getränk eintragen", "记录喝水")),
            ActionDescriptor(HydrationIds.ACTION_EDIT, t("Correct a drink", "Getränk korrigieren", "更正喝水记录")),
            ActionDescriptor(HydrationIds.ACTION_DELETE, t("Delete a drink", "Getränk löschen", "删除喝水记录")),
        ),
    )

    /** Builds the quick-add widget: three amounts from [config] and a custom amount. */
    fun quickAddWidget(config: HydrationConfig) = WidgetSpec(
        id = "hydration-quick-add", preset = "actions", title = t("Log a drink", "Getränk eintragen", "记录喝水"), span = 2,
        options = buildJsonObject {
            putJsonArray("buttons") {
                for (ml in config.quickMl) {
                    addJsonObject {
                        putJsonObject("label") {
                            put("en", "+$ml ml")
                            put("de", "+$ml ml")
                            put("zh", "+${ml}毫升")
                        }
                        put("action", HydrationIds.ACTION_INTAKE)
                        putJsonObject("args") { put("ml", ml) }
                    }
                }
                addJsonObject {
                    putJsonObject("label") {
                        put("en", "Other…")
                        put("de", "Andere…")
                        put("zh", "其他……")
                    }
                    put("action", HydrationIds.ACTION_INTAKE)
                    putJsonObject("input") {
                        put("arg", "ml")
                        put("unit", "ml")
                        put("min", 1)
                        put("max", HydrationDefaults.MAX_SINGLE_INTAKE_ML)
                        put("default", config.glassMl)
                    }
                }
            }
        },
    )

    private fun query(metric: MetricId, range: String, bucket: String? = null, agg: String? = null): JsonObject = buildJsonObject {
        put("metric", metric.value)
        put("range", range)
        bucket?.let { put("bucket", it) }
        agg?.let { put("agg", it) }
    }

    private fun item(metric: MetricId, label: LocalizedText, agg: String? = null, unit: String? = null): JsonObject = buildJsonObject {
        put("metric", metric.value)
        put("range", "today")
        agg?.let { put("agg", it) }
        putJsonObject("label") { label.values.forEach { (k, v) -> put(k, v) } }
        unit?.let { put("unit", it) }
    }

    private fun column(metric: MetricId, label: LocalizedText, agg: String? = null, unit: String? = null): JsonObject = buildJsonObject {
        put("metric", metric.value)
        put("range", "days:7")
        put("bucket", "day")
        agg?.let { put("agg", it) }
        putJsonObject("label") { label.values.forEach { (k, v) -> put(k, v) } }
        unit?.let { put("unit", it) }
    }
}
