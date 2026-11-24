package com.yusuaois.stillalive.core.model.widget

import com.yusuaois.stillalive.core.model.data.Bucket
import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.id.DataIds
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.json.ModelJson
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.text.LocalizedTextSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** A typed binding of a widget. */
sealed interface WidgetBinding {
    /**
     * `{"metric": …, "range": …, "offset"?: …, "bucket"?: …, "agg"?: …}` — the `MetricQuery` JSON.
     * Items of `day_summary` and columns of `table` may also carry a `label` and a display `unit`.
     */
    data class Metric(val query: MetricQuery, val label: LocalizedText? = null, val unit: String? = null) : WidgetBinding

    /** `{"state": "core.activity.posture", "range"?: "today"}` */
    data class State(val state: StateId, val range: TimeRange?) : WidgetBinding

    /** `{"events": "hydration.intake", "where"?: {…}, "range"?: "today", "limit"?: 10}` */
    data class Events(val filter: EventFilter, val range: TimeRange, val limit: Int) : WidgetBinding
}

enum class BindingKind { METRIC, STATE, EVENTS }

/** Which direction of a value is desirable — colours deltas and decides whether a goal is a target or a limit. */
enum class Better(val id: String) { HIGHER("higher"), LOWER("lower") }

/** Comparison period of the `kpi` preset: the same query shifted into the past. */
enum class CompareTo(val id: String, val offset: Duration) { YESTERDAY("yesterday", (-1).days), LAST_WEEK("last_week", (-7).days) }

/**
 * A button of the `actions` preset: invokes an action of the widget's owner. With [input] the user first enters a
 * number, which is added to the arguments (e.g. a custom amount in ml).
 */
data class WidgetButton(val label: LocalizedText, val action: String, val args: JsonObject, val input: ButtonInput? = null)

/** `{"arg": "ml", "unit"?: "ml", "min": 1, "max": 2000, "default"?: 300}` */
data class ButtonInput(val arg: String, val unit: String?, val min: Double, val max: Double, val default: Double?)

/**
 * Preset options. [unit] is a display unit ([DisplayUnits]) and [goal] is in display units; [movingAverage] counts
 * buckets; [day] is relative to today (−1 = yesterday); `pivot` groups events by the payload fields [rows] and
 * [columns] and shows the share whose [value] field is 1.
 */
data class WidgetOptions(
    val unit: String? = null,
    val compareTo: CompareTo? = null,
    val goal: Double? = null,
    val better: Better? = null,
    val showConfidence: Boolean = true,
    val buttons: List<WidgetButton> = emptyList(),
    val movingAverage: Int? = null,
    val averageLine: Boolean = false,
    val editAction: String? = null,
    val editField: String? = null,
    val deleteAction: String? = null,
    val day: Int = -1,
    val rows: String? = null,
    val columns: String? = null,
    val value: String? = null,
)

/** A spec that passed validation, with typed bindings (several only for `line`). */
data class ParsedWidget(val spec: WidgetSpec, val bindings: Map<String, List<WidgetBinding>>, val options: WidgetOptions) {
    fun binding(name: String): WidgetBinding? = bindings[name]?.firstOrNull()
    fun metric(name: String): MetricQuery? = (binding(name) as? WidgetBinding.Metric)?.query
    fun metrics(name: String): List<MetricQuery> = bindings[name].orEmpty().mapNotNull { (it as? WidgetBinding.Metric)?.query }
}

sealed interface WidgetValidation {
    data class Valid(val widget: ParsedWidget) : WidgetValidation
    data class Invalid(val errors: List<String>) : WidgetValidation
}

/** What the validator may look up in the data catalog (the DataHub's catalog implements it). */
interface WidgetCatalog {
    fun metric(id: MetricId): MetricDescriptor?
    fun state(id: StateId): StateDescriptor?
    fun event(type: EventType): EventDescriptor?
}

/** Display units of widgets and how they relate to the canonical units. */
object DisplayUnits {
    private val COMPATIBLE: Map<String, Set<String>> = mapOf(
        Units.MILLISECOND to setOf("ms", "s", "min", "h"),
        Units.SECOND to setOf("s", "min", "h"),
        Units.RATIO to setOf("ratio", "%"),
        Units.MILLILITRE to setOf("ml", "l"),
        Units.COUNT to setOf("count"),
        Units.STEPS to setOf("steps"),
    )

    val ALL: Set<String> = COMPATIBLE.values.flatten().toSortedSet()

    fun compatible(unit: String, display: String): Boolean = COMPATIBLE[unit]?.contains(display) == true

    /** Display units that make sense for a metric in [unit] (wizard choices). */
    fun choicesFor(unit: String): List<String> = COMPATIBLE[unit]?.toList().orEmpty()

    /** Canonical units per display unit, e.g. 1 min = 60 000 ms (divisions by these are exact for whole values). */
    private fun perDisplayUnit(unit: String, display: String?): Double = when {
        display == null || display == unit -> 1.0
        unit == Units.MILLISECOND -> when (display) { "s" -> 1_000.0; "min" -> 60_000.0; "h" -> 3_600_000.0; else -> 1.0 }
        unit == Units.SECOND -> when (display) { "min" -> 60.0; "h" -> 3_600.0; else -> 1.0 }
        unit == Units.MILLILITRE && display == "l" -> 1_000.0
        else -> 1.0
    }

    private fun isPercent(unit: String, display: String?) = unit == Units.RATIO && display == "%"

    fun toDisplay(value: Double, unit: String, display: String?): Double =
        if (isPercent(unit, display)) value * 100 else value / perDisplayUnit(unit, display)

    fun toCanonical(value: Double, unit: String, display: String?): Double =
        if (isPercent(unit, display)) value / 100 else value * perDisplayUnit(unit, display)
}

/**
 * Per-preset schemas and strict validation of `WidgetSpec`: unknown or missing parts, unknown IDs, disallowed
 * aggregations, incompatible units and oversized charts are errors. Without a catalog only the structure is checked.
 */
object WidgetPresets {
    /** A binding slot of a schema; [bucketed] = the metric query must have a bucket, false = it must not have one. */
    data class BindingSlot(
        val name: String,
        val kind: BindingKind,
        val required: Boolean,
        val maxCount: Int = 1,
        val bucketed: Boolean = false,
        val unit: String? = null,
        val labelled: Boolean = false,
        val bucket: Bucket? = null,
        val range: TimeRange? = null,
        val maxLimit: Int = MAX_LIST_LIMIT,
    )

    enum class OptionType { DISPLAY_UNIT, COMPARE_TO, GOAL, BETTER, BOOL, BUTTONS, MOVING_AVERAGE, ACTION, FIELD, DAY }

    data class Schema(val preset: String, val bindings: List<BindingSlot>, val options: Map<String, OptionType>, val maxBuckets: Int = 0)

    const val MAX_LIST_LIMIT = 50
    const val MAX_PIVOT_LIMIT = 2_000
    const val MAX_BUTTONS = 4
    /** 48 half hours of a day, 50 on the day the clocks go back. */
    const val MAX_BARS = 50
    const val MAX_LINE_POINTS = 1_500
    const val MAX_SUMMARY_ITEMS = 8
    const val MAX_TABLE_COLUMNS = 5
    const val MAX_TABLE_DAYS = 14
    const val MAX_MOVING_AVERAGE = 12
    const val MAX_DAYS_BACK = 60
    private val ACTION_NAME = Regex("^[a-z][a-z0-9_]{0,31}$")
    private val FIELD_NAME = Regex("^[a-zA-Z][a-zA-Z0-9_]{0,31}$")
    private val METRIC_FIELDS = setOf("metric", "range", "offset", "bucket", "agg")
    private val ITEM_FIELDS = setOf("label", "unit")

    val SCHEMAS: Map<String, Schema> = listOf(
        Schema("status", listOf(BindingSlot("value", BindingKind.STATE, true)), mapOf("showConfidence" to OptionType.BOOL)),
        Schema(
            "kpi", listOf(BindingSlot("value", BindingKind.METRIC, true)),
            mapOf("unit" to OptionType.DISPLAY_UNIT, "compareTo" to OptionType.COMPARE_TO, "better" to OptionType.BETTER),
        ),
        Schema(
            "progress", listOf(BindingSlot("value", BindingKind.METRIC, true), BindingSlot("goal", BindingKind.METRIC, false)),
            mapOf("unit" to OptionType.DISPLAY_UNIT, "goal" to OptionType.GOAL, "better" to OptionType.BETTER),
        ),
        Schema(
            "line", listOf(BindingSlot("series", BindingKind.METRIC, true, maxCount = 3, bucketed = true), BindingSlot("markers", BindingKind.EVENTS, false)),
            mapOf("unit" to OptionType.DISPLAY_UNIT, "movingAverage" to OptionType.MOVING_AVERAGE, "averageLine" to OptionType.BOOL), MAX_LINE_POINTS,
        ),
        Schema(
            "bar", listOf(BindingSlot("series", BindingKind.METRIC, true, bucketed = true), BindingSlot("markers", BindingKind.EVENTS, false)),
            mapOf("unit" to OptionType.DISPLAY_UNIT, "movingAverage" to OptionType.MOVING_AVERAGE, "averageLine" to OptionType.BOOL), MAX_BARS,
        ),
        Schema("timeline", listOf(BindingSlot("value", BindingKind.STATE, true)), emptyMap()),
        Schema("countdown", listOf(BindingSlot("target", BindingKind.METRIC, true, unit = Units.EPOCH_MILLISECOND)), emptyMap()),
        Schema(
            "list", listOf(BindingSlot("events", BindingKind.EVENTS, true)),
            mapOf("editAction" to OptionType.ACTION, "editField" to OptionType.FIELD, "deleteAction" to OptionType.ACTION),
        ),
        Schema("actions", emptyList(), mapOf("buttons" to OptionType.BUTTONS)),
        Schema(
            "day_summary", listOf(BindingSlot("items", BindingKind.METRIC, true, maxCount = MAX_SUMMARY_ITEMS, labelled = true, range = TimeRange.Today)),
            mapOf("day" to OptionType.DAY),
        ),
        Schema(
            "table", listOf(BindingSlot("columns", BindingKind.METRIC, true, maxCount = MAX_TABLE_COLUMNS, bucketed = true, labelled = true, bucket = Bucket.DAY)),
            mapOf("averageLine" to OptionType.BOOL), MAX_TABLE_DAYS + 1,
        ),
        Schema(
            "pivot", listOf(BindingSlot("events", BindingKind.EVENTS, true, maxLimit = MAX_PIVOT_LIMIT)),
            mapOf("rows" to OptionType.FIELD, "columns" to OptionType.FIELD, "value" to OptionType.FIELD),
        ),
    ).associateBy { it.preset }

    private val MIXED_UNITS = setOf("day_summary", "table")

    init {
        check(SCHEMAS.keys == WidgetSpec.PRESETS) { "Every preset needs a schema" }
    }

    fun validate(spec: WidgetSpec, catalog: WidgetCatalog? = null): WidgetValidation {
        val errors = mutableListOf<String>()
        val schema = SCHEMAS[spec.preset] ?: return WidgetValidation.Invalid(listOf("Unknown preset '${spec.preset}'"))

        spec.bindings.keys.filter { name -> schema.bindings.none { it.name == name } }.forEach { errors += "Unknown binding '$it' for ${spec.preset}" }
        val bindings = mutableMapOf<String, List<WidgetBinding>>()
        for (slot in schema.bindings) {
            val raw = spec.bindings[slot.name]
            if (raw == null) {
                if (slot.required) errors += "Missing binding '${slot.name}'"
                continue
            }
            if (raw is JsonArray && slot.maxCount == 1) {
                errors += "Binding '${slot.name}' takes one value, not a list"
                continue
            }
            val elements = if (raw is JsonArray) raw.toList() else listOf(raw)
            if (elements.isEmpty() || elements.size > slot.maxCount) {
                errors += "Binding '${slot.name}' takes 1..${slot.maxCount} values"
                continue
            }
            val parsed = elements.mapNotNull { parseBinding(schema, slot, it, catalog, errors) }
            if (parsed.size == elements.size) bindings[slot.name] = parsed
        }

        val options = parseOptions(spec, schema, errors)
        crossChecks(spec, bindings, options, catalog, errors)
        return if (errors.isEmpty()) WidgetValidation.Valid(ParsedWidget(spec, bindings, options)) else WidgetValidation.Invalid(errors.distinct())
    }

    private fun parseBinding(schema: Schema, slot: BindingSlot, element: JsonElement, catalog: WidgetCatalog?, errors: MutableList<String>): WidgetBinding? {
        val obj = element as? JsonObject ?: run { errors += "Binding '${slot.name}' must be an object"; return null }
        return try {
            when (slot.kind) {
                BindingKind.METRIC -> parseMetric(schema, slot, obj, catalog, errors)
                BindingKind.STATE -> {
                    val id = (obj["state"] as? JsonPrimitive)?.content ?: run { errors += "Binding '${slot.name}' needs 'state'"; return null }
                    unknownFields(obj, setOf("state", "range"), slot.name, errors)
                    val state = StateId(id)
                    if (catalog != null && catalog.state(state) == null) errors += "Unknown state $id"
                    WidgetBinding.State(state, (obj["range"] as? JsonPrimitive)?.content?.let(TimeRange::parse))
                }
                BindingKind.EVENTS -> {
                    val type = (obj["events"] as? JsonPrimitive)?.content ?: run { errors += "Binding '${slot.name}' needs 'events'"; return null }
                    unknownFields(obj, setOf("events", "where", "range", "limit"), slot.name, errors)
                    val where = (obj["where"] as? JsonObject)?.mapValues { (key, value) ->
                        value as? JsonPrimitive ?: throw IllegalArgumentException("'where.$key' must be a plain value")
                    } ?: emptyMap()
                    val limit = obj["limit"]?.let { (it as? JsonPrimitive)?.intOrNull ?: -1 } ?: 10
                    if (limit !in 1..slot.maxLimit) errors += "'limit' must be within 1..${slot.maxLimit}"
                    val filter = EventFilter(type, where)
                    if (!filter.isPrefix) {
                        DataIds.requireValid(type)
                        if (catalog != null && catalog.event(EventType(type)) == null) errors += "Unknown event type $type"
                    }
                    WidgetBinding.Events(filter, (obj["range"] as? JsonPrimitive)?.content?.let(TimeRange::parse) ?: TimeRange.Today, limit)
                }
            }
        } catch (e: IllegalArgumentException) { // includes SerializationException
            errors += "Binding '${slot.name}': ${e.message?.lineSequence()?.firstOrNull() ?: e}"
            null
        }
    }

    private fun parseMetric(schema: Schema, slot: BindingSlot, obj: JsonObject, catalog: WidgetCatalog?, errors: MutableList<String>): WidgetBinding? {
        if ("metric" !in obj) { errors += "Binding '${slot.name}' needs 'metric'"; return null }
        if ("range" !in obj) { errors += "Binding '${slot.name}' needs 'range'"; return null }
        unknownFields(obj, if (slot.labelled) METRIC_FIELDS + ITEM_FIELDS else METRIC_FIELDS, slot.name, errors)
        val query = ModelJson.decodeFromJsonElement(MetricQuery.serializer(), JsonObject(obj.filterKeys { it in METRIC_FIELDS }))
        val label = if (slot.labelled) obj["label"]?.let { runCatching { ModelJson.decodeFromJsonElement(LocalizedTextSerializer, it) }.getOrNull() ?: run { errors += "Binding '${slot.name}': 'label' needs an English text"; null } } else null
        val display = if (slot.labelled) obj["unit"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString && p.content in DisplayUnits.ALL }?.content ?: run { errors += "Binding '${slot.name}': 'unit' must be one of ${DisplayUnits.ALL}"; null } } else null
        val bucket = query.bucket
        if (slot.bucket != null && bucket != slot.bucket) errors += "Binding '${slot.name}' needs the bucket '${slot.bucket.label}'"
        if (slot.range != null && query.range != slot.range) errors += "Binding '${slot.name}' needs the range '${TimeRange.format(slot.range)}' (the card selects the day)"
        if (slot.range != null && query.offset != null) errors += "Binding '${slot.name}' must not have an 'offset' (the card selects the day)"
        if (slot.bucketed && bucket == null) errors += "Binding '${slot.name}' needs a 'bucket'"
        if (!slot.bucketed && bucket != null) errors += "Binding '${slot.name}' shows one value and must not have a 'bucket'"
        if (slot.bucketed && bucket != null && schema.maxBuckets > 0) {
            val count = maxSpan(query.range).inWholeMilliseconds / bucketLength(bucket).inWholeMilliseconds
            if (count > schema.maxBuckets) errors += "Binding '${slot.name}' yields up to $count ${bucket.label} buckets; ${schema.preset} shows at most ${schema.maxBuckets}"
        }
        catalog?.let { c ->
            val metric = c.metric(query.metric)
            if (metric == null) {
                errors += "Unknown metric ${query.metric}"
            } else {
                val agg = query.agg
                if (agg != null && agg !in metric.aggregations) errors += "Aggregation ${agg.name.lowercase()} is not allowed for ${query.metric}"
                if (slot.unit != null && metric.unit != slot.unit) errors += "${query.metric} has unit ${metric.unit}; '${slot.name}' needs ${slot.unit}"
                if (display != null && !DisplayUnits.compatible(metric.unit, display)) {
                    errors += "Display unit '$display' does not fit metric unit ${metric.unit} (choose from ${DisplayUnits.choicesFor(metric.unit)})"
                }
            }
        }
        return WidgetBinding.Metric(query, label, display)
    }

    private fun crossChecks(spec: WidgetSpec, bindings: Map<String, List<WidgetBinding>>, options: WidgetOptions, catalog: WidgetCatalog?, errors: MutableList<String>) {
        if (spec.preset == "progress" && spec.bindings["goal"] == null && options.goal == null) {
            errors += "progress needs a 'goal' binding or a 'goal' option"
        }
        if (spec.preset == "progress" && spec.bindings["goal"] != null && options.goal != null) {
            errors += "progress takes either a 'goal' binding or a 'goal' option, not both"
        }
        if (spec.preset == "pivot" && (options.rows == null || options.columns == null || options.value == null)) {
            errors += "A pivot needs the options 'rows', 'columns' and 'value'"
        }
        if (options.editField != null && options.editAction == null) errors += "Option 'editField' needs an 'editAction'"
        if (options.editAction != null && options.editField == null) errors += "Option 'editAction' needs an 'editField' (the payload field to edit)"
        if (catalog == null || spec.preset in MIXED_UNITS) return
        val units = bindings.values.flatten().filterIsInstance<WidgetBinding.Metric>().mapNotNull { catalog.metric(it.query.metric)?.unit }.distinct()
        if (units.size > 1) errors += "All metrics of a ${spec.preset} widget need the same unit, found $units"
        val display = options.unit
        val unit = units.firstOrNull()
        if (display != null && unit != null && !DisplayUnits.compatible(unit, display)) {
            errors += "Display unit '$display' does not fit metric unit $unit (choose from ${DisplayUnits.choicesFor(unit)})"
        }
    }

    private fun unknownFields(obj: JsonObject, allowed: Set<String>, name: String, errors: MutableList<String>) {
        obj.keys.filter { it !in allowed }.forEach { errors += "Binding '$name' has an unknown field '$it'" }
    }

    private fun parseOptions(spec: WidgetSpec, schema: Schema, errors: MutableList<String>): WidgetOptions {
        var options = WidgetOptions()
        for ((name, value) in spec.options) {
            val type = schema.options[name]
            if (type == null) {
                errors += "Unknown option '$name' for ${spec.preset}"
                continue
            }
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            when (type) {
                OptionType.DISPLAY_UNIT ->
                    if (text == null || text !in DisplayUnits.ALL) errors += "Option 'unit' must be one of ${DisplayUnits.ALL}" else options = options.copy(unit = text)
                OptionType.COMPARE_TO -> {
                    val compare = CompareTo.entries.firstOrNull { it.id == text }
                    if (compare == null) errors += "Option 'compareTo' must be one of ${CompareTo.entries.map { it.id }}" else options = options.copy(compareTo = compare)
                }
                OptionType.BETTER -> {
                    val better = Better.entries.firstOrNull { it.id == text }
                    if (better == null) errors += "Option 'better' must be one of ${Better.entries.map { it.id }}" else options = options.copy(better = better)
                }
                OptionType.GOAL -> {
                    val number = (value as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
                    if (number == null || number <= 0 || number.isInfinite()) errors += "Option 'goal' must be a positive number" else options = options.copy(goal = number)
                }
                OptionType.BOOL -> {
                    val flag = (value as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
                    when {
                        flag == null -> errors += "Option '$name' must be true or false"
                        name == "averageLine" -> options = options.copy(averageLine = flag)
                        else -> options = options.copy(showConfidence = flag)
                    }
                }
                OptionType.BUTTONS -> options = options.copy(buttons = parseButtons(value, errors))
                OptionType.MOVING_AVERAGE -> {
                    val n = (value as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
                    if (n == null || n !in 2..MAX_MOVING_AVERAGE) errors += "Option 'movingAverage' must be a number of buckets within 2..$MAX_MOVING_AVERAGE"
                    else options = options.copy(movingAverage = n)
                }
                OptionType.ACTION -> when {
                    text == null || !ACTION_NAME.matches(text) -> errors += "Option '$name' must be an action name"
                    name == "editAction" -> options = options.copy(editAction = text)
                    else -> options = options.copy(deleteAction = text)
                }
                OptionType.FIELD ->
                    if (text == null || !FIELD_NAME.matches(text)) errors += "Option '$name' must be a payload field name"
                    else options = when (name) {
                        "rows" -> options.copy(rows = text)
                        "columns" -> options.copy(columns = text)
                        "value" -> options.copy(value = text)
                        else -> options.copy(editField = text)
                    }
                OptionType.DAY -> {
                    val n = (value as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
                    if (n == null || n !in -MAX_DAYS_BACK..0) errors += "Option 'day' must be within -$MAX_DAYS_BACK..0 (0 = today, -1 = yesterday)"
                    else options = options.copy(day = n)
                }
            }
        }
        if (schema.options["buttons"] == OptionType.BUTTONS && "buttons" !in spec.options) errors += "actions needs 1..$MAX_BUTTONS 'buttons'"
        return options
    }

    private fun parseButtons(value: JsonElement, errors: MutableList<String>): List<WidgetButton> {
        val array = value as? JsonArray ?: run { errors += "Option 'buttons' must be a list"; return emptyList() }
        if (array.isEmpty() || array.size > MAX_BUTTONS) {
            errors += "actions needs 1..$MAX_BUTTONS 'buttons'"
            return emptyList()
        }
        return array.mapIndexedNotNull { i, element ->
            val button = element as? JsonObject ?: run { errors += "Button ${i + 1} must be an object"; return@mapIndexedNotNull null }
            button.keys.filter { it !in setOf("label", "action", "args", "input") }.forEach { errors += "Button ${i + 1} has an unknown field '$it'" }
            val action = (button["action"] as? JsonPrimitive)?.content
            if (action == null || !ACTION_NAME.matches(action)) {
                errors += "Button ${i + 1} needs a valid 'action'"
                return@mapIndexedNotNull null
            }
            val label = button["label"]?.let { runCatching { ModelJson.decodeFromJsonElement(LocalizedTextSerializer, it) }.getOrNull() }
            if (label == null) {
                errors += "Button ${i + 1} needs a 'label' with an English text"
                return@mapIndexedNotNull null
            }
            val args = button["args"]
            if (args != null && args !is JsonObject) {
                errors += "Button ${i + 1}: 'args' must be an object"
                return@mapIndexedNotNull null
            }
            val input = button["input"]?.let { parseInput(it, i, errors) ?: return@mapIndexedNotNull null }
            WidgetButton(label, action, args ?: JsonObject(emptyMap()), input)
        }
    }

    private fun parseInput(value: JsonElement, i: Int, errors: MutableList<String>): ButtonInput? {
        val obj = value as? JsonObject ?: run { errors += "Button ${i + 1}: 'input' must be an object"; return null }
        obj.keys.filter { it !in setOf("arg", "unit", "min", "max", "default") }.forEach { errors += "Button ${i + 1}: 'input' has an unknown field '$it'" }
        val arg = (obj["arg"] as? JsonPrimitive)?.content?.takeIf { FIELD_NAME.matches(it) }
        val min = (obj["min"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
        val max = (obj["max"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
        val default = obj["default"]?.let { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.doubleOrNull ?: Double.NaN }
        val unit = obj["unit"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: "" }
        return when {
            arg == null -> { errors += "Button ${i + 1}: 'input' needs an 'arg' name"; null }
            min == null || max == null || min >= max -> { errors += "Button ${i + 1}: 'input' needs numbers 'min' < 'max'"; null }
            default != null && (default.isNaN() || default !in min..max) -> { errors += "Button ${i + 1}: 'input.default' must lie within min..max"; null }
            unit != null && unit !in DisplayUnits.ALL -> { errors += "Button ${i + 1}: 'input.unit' must be one of ${DisplayUnits.ALL}"; null }
            else -> ButtonInput(arg, unit, min, max, default)
        }
    }

    /** Upper bound of a range's length, for the chart-size check (DST days count as 25 h). */
    private fun maxSpan(range: TimeRange): Duration = when (range) {
        TimeRange.Today, TimeRange.Yesterday -> 25.hours
        TimeRange.ThisWeek -> 7.days + 1.hours
        is TimeRange.Last -> range.duration
        is TimeRange.Days -> range.count.days + 1.hours
        is TimeRange.Absolute -> (range.to - range.from).milliseconds
    }

    private fun bucketLength(bucket: Bucket): Duration = when (bucket) {
        Bucket.MINUTE -> 1.minutes
        Bucket.HALF_HOUR -> 30.minutes
        Bucket.HOUR -> 1.hours
        Bucket.DAY -> 1.days
    }
}
