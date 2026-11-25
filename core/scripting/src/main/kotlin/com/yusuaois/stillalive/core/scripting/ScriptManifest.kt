package com.yusuaois.stillalive.core.scripting

import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.id.DataIds
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.json.ModelJson
import com.yusuaois.stillalive.core.model.query.DurationText
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.text.LocalizedTextSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** What a script may do; the user confirms the list when saving or importing the script. */
sealed interface ScriptCapability {
    val text: String

    /** Read metrics, states and events whose ID matches [pattern] (an ID or a prefix ending in `.*`). */
    data class DataRead(val pattern: String) : ScriptCapability {
        override val text: String get() = "$PREFIX$pattern"
        fun matches(id: String): Boolean = if (pattern.endsWith(".*")) id.startsWith(pattern.removeSuffix("*")) else id == pattern

        companion object {
            const val PREFIX = "data.read:"
        }
    }

    data object MetricsWrite : ScriptCapability { override val text = "metrics.write" }
    data object EventsEmit : ScriptCapability { override val text = "events.emit" }
    data object Notify : ScriptCapability { override val text = "notify" }
    data object Widgets : ScriptCapability { override val text = "widgets" }
    data object Storage : ScriptCapability { override val text = "storage" }

    companion object {
        private val SIMPLE = listOf(MetricsWrite, EventsEmit, Notify, Widgets, Storage).associateBy { it.text }
        private val PATTERN = Regex("""^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)*(\.\*)?$""")

        fun parse(text: String): ScriptCapability? {
            SIMPLE[text]?.let { return it }
            if (!text.startsWith(DataRead.PREFIX)) return null
            val pattern = text.removePrefix(DataRead.PREFIX)
            return if (PATTERN.matches(pattern) && (pattern.endsWith(".*") || DataIds.isValid(pattern))) DataRead(pattern) else null
        }
    }
}

sealed interface ScriptTrigger {
    /** Every [period] (aligned to local midnight), at least once a minute apart. */
    data class Every(val period: Duration) : ScriptTrigger

    /** Every event matching [filter] (needs a `data.read` capability that covers the event type). */
    data class OnEvent(val filter: EventFilter) : ScriptTrigger
}

/** A metric the script publishes as `user.<scriptId>.<id>` (source: pushed points). */
data class ScriptMetric(
    val id: String,
    val name: LocalizedText,
    val description: LocalizedText?,
    val unit: String,
    val aggregations: Set<Aggregation>,
    val defaultAggregation: Aggregation,
)

/** A script's validated manifest; the script runs as a plugin in the `user.<id>` namespace. */
data class ScriptManifest(
    val id: String,
    val name: LocalizedText,
    val version: String,
    val description: LocalizedText?,
    val capabilities: Set<ScriptCapability>,
    val triggers: List<ScriptTrigger>,
    val metrics: List<ScriptMetric>,
) {
    val pluginId: PluginId get() = PluginId(namespace)
    val namespace: String get() = "${DataIds.USER}.$id"

    fun has(capability: ScriptCapability): Boolean = capability in capabilities

    val dataScopes: List<ScriptCapability.DataRead> get() = capabilities.filterIsInstance<ScriptCapability.DataRead>()

    companion object {
        val ID = Regex("^[a-z][a-z0-9_]{0,31}$")
        val LOCAL_NAME = Regex("^[a-z][a-z0-9_]{0,47}$")
        val MIN_PERIOD: Duration = 1.minutes
        private val KEYS = setOf("id", "name", "version", "description", "capabilities", "triggers", "metrics")
        private val METRIC_KEYS = setOf("id", "name", "description", "unit", "aggregations", "default")

        /** Strict validation of the `manifest` export (as JSON); every problem is reported, not only the first. */
        fun parse(json: JsonElement?): ScriptManifestResult {
            val errors = mutableListOf<String>()
            val obj = json as? JsonObject ?: return ScriptManifestResult.Invalid(listOf("The script must export a 'manifest' object"))
            obj.keys.filter { it !in KEYS }.forEach { errors += "manifest: unknown field '$it'" }

            val id = obj.string("id")
            if (id == null || !ID.matches(id)) errors += "manifest.id must match [a-z][a-z0-9_]{0,31}, e.g. \"focus_breaks\""
            val name = obj["name"].localized()
            if (name == null) errors += "manifest.name must be a text or {\"en\": …, \"de\": …}"
            val version = obj.string("version")
            if (version.isNullOrBlank() || version.length > 16) errors += "manifest.version must be a short text, e.g. \"1.0.0\""
            val description = obj["description"]?.let { it.localized() ?: run { errors += "manifest.description must be a text"; null } }

            val capabilities = linkedSetOf<ScriptCapability>()
            when (val caps = obj["capabilities"]) {
                null -> Unit
                is JsonArray -> caps.forEach { c ->
                    val text = (c as? JsonPrimitive)?.takeIf { it.isString }?.content
                    val cap = text?.let(ScriptCapability::parse)
                    if (cap == null) errors += "Unknown capability ${c} (data.read:<id or prefix.*>, metrics.write, events.emit, notify, widgets, storage)" else capabilities += cap
                }
                else -> errors += "manifest.capabilities must be a list"
            }

            val triggers = mutableListOf<ScriptTrigger>()
            when (val list = obj["triggers"]) {
                null -> Unit
                is JsonArray -> list.forEachIndexed { i, t -> parseTrigger(i, t, capabilities, errors)?.let(triggers::add) }
                else -> errors += "manifest.triggers must be a list"
            }

            val metrics = mutableListOf<ScriptMetric>()
            when (val list = obj["metrics"]) {
                null -> Unit
                is JsonArray -> list.forEachIndexed { i, m -> parseMetric(i, m, errors)?.let(metrics::add) }
                else -> errors += "manifest.metrics must be a list"
            }
            if (metrics.size > ScriptLimits.MAX_METRICS) errors += "At most ${ScriptLimits.MAX_METRICS} metrics per script"
            metrics.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach { errors += "Metric '$it' is declared twice" }
            if (metrics.isNotEmpty() && ScriptCapability.MetricsWrite !in capabilities) errors += "Declaring metrics needs the capability metrics.write"

            if (errors.isNotEmpty() || id == null || name == null || version == null) return ScriptManifestResult.Invalid(errors)
            return ScriptManifestResult.Valid(ScriptManifest(id, name, version, description, capabilities, triggers, metrics))
        }

        private fun parseTrigger(i: Int, t: JsonElement, capabilities: Set<ScriptCapability>, errors: MutableList<String>): ScriptTrigger? {
            val obj = t as? JsonObject ?: run { errors += "Trigger ${i + 1} must be an object"; return null }
            val every = obj.string("every")
            val event = obj.string("event")
            obj.keys.filter { it !in setOf("every", "event", "where") }.forEach { errors += "Trigger ${i + 1}: unknown field '$it'" }
            return when {
                every != null && event == null -> {
                    val period = runCatching { DurationText.parse(every) }.getOrNull()
                    if (period == null || period < MIN_PERIOD) {
                        errors += "Trigger ${i + 1}: 'every' needs a duration of at least 1m (e.g. \"10m\", \"1h\")"
                        null
                    } else {
                        ScriptTrigger.Every(period)
                    }
                }
                event != null && every == null -> {
                    val where = (obj["where"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.let { k to it } }?.toMap() ?: emptyMap()
                    val filter = runCatching { EventFilter(event, where) }.getOrNull()
                    val typeOk = filter != null && (filter.isPrefix || DataIds.isValid(event))
                    if (!typeOk) {
                        errors += "Trigger ${i + 1}: invalid event type '$event'"
                        null
                    } else {
                        val probe = event.removeSuffix(".*") + if (filter.isPrefix) ".x" else ""
                        val covered = capabilities.filterIsInstance<ScriptCapability.DataRead>().any { it.matches(probe) }
                        if (!covered) errors += "Trigger ${i + 1}: subscribing to '$event' needs the capability data.read:$event"
                        ScriptTrigger.OnEvent(filter)
                    }
                }
                else -> {
                    errors += "Trigger ${i + 1} needs either 'every' or 'event'"
                    null
                }
            }
        }

        private fun parseMetric(i: Int, m: JsonElement, errors: MutableList<String>): ScriptMetric? {
            val obj = m as? JsonObject ?: run { errors += "Metric ${i + 1} must be an object"; return null }
            obj.keys.filter { it !in METRIC_KEYS }.forEach { errors += "Metric ${i + 1}: unknown field '$it'" }
            return parseMetricObject(obj, "Metric ${i + 1}", errors)
        }

        /** Shared by the manifest and `sa.metrics.define`. */
        fun parseMetricObject(obj: JsonObject, label: String, errors: MutableList<String>): ScriptMetric? {
            val id = obj.string("id")
            if (id == null || !LOCAL_NAME.matches(id)) {
                errors += "$label: 'id' must match [a-z][a-z0-9_]{0,47} (the metric becomes user.<script>.<id>)"
                return null
            }
            val name = obj["name"]?.localized() ?: LocalizedText.verbatim(id)
            val unit = obj.string("unit") ?: Units.DIMENSIONLESS
            if (unit !in Units.ALL) errors += "$label: unknown unit '$unit' (${Units.ALL.sorted().joinToString()})"
            val aggregations = (obj["aggregations"] as? JsonArray)?.mapNotNull { a -> aggregation((a as? JsonPrimitive)?.content) }?.toSet()
                ?: setOf(Aggregation.LAST, Aggregation.AVG, Aggregation.MIN, Aggregation.MAX, Aggregation.SUM, Aggregation.COUNT)
            if (aggregations.isEmpty()) errors += "$label: 'aggregations' must list at least one of sum, avg, min, max, last, count"
            val default = obj.string("default")?.let { aggregation(it) ?: run { errors += "$label: unknown default aggregation '$it'"; null } }
                ?: if (Aggregation.LAST in aggregations) Aggregation.LAST else aggregations.firstOrNull()
            if (default != null && default !in aggregations) errors += "$label: the default aggregation must be one of its aggregations"
            if (errors.isNotEmpty() || default == null || unit !in Units.ALL) return null
            return ScriptMetric(id, name, obj["description"]?.localized(), unit, aggregations, default)
        }

        private fun aggregation(text: String?): Aggregation? = Aggregation.entries.firstOrNull { it.name.equals(text, ignoreCase = true) }

        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonElement?.localized(): LocalizedText? =
            this?.let { runCatching { ModelJson.decodeFromJsonElement(LocalizedTextSerializer, it) }.getOrNull() }
    }
}

sealed interface ScriptManifestResult {
    data class Valid(val manifest: ScriptManifest) : ScriptManifestResult
    data class Invalid(val errors: List<String>) : ScriptManifestResult
}

/** Sandbox limits, enforced by the engine (time, memory, stack) and by the bridge (the rest). */
object ScriptLimits {
    const val TIMEOUT_MS = 2_000L
    const val MEMORY_BYTES = 16L * 1024 * 1024
    const val STACK_BYTES = 512L * 1024
    const val STORAGE_BYTES = 64 * 1024
    const val MAX_METRICS = 16
    const val MAX_WIDGETS = 8
    const val EVENTS_PER_MINUTE = 60
    const val MAX_QUERY_EVENTS = 200
    const val LOG_ENTRIES = 500
    const val MAX_SOURCE_CHARS = 64 * 1024
}
