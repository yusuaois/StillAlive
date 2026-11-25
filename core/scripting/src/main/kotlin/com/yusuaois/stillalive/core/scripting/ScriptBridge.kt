package com.yusuaois.stillalive.core.scripting

import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.Resolution
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.data.ValueType
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.json.ModelJson
import com.yusuaois.stillalive.core.model.query.DurationText
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.MetricSeries
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.text.LocalizedTextSerializer
import com.yusuaois.stillalive.core.model.widget.WidgetBinding
import com.yusuaois.stillalive.core.model.widget.WidgetPresets
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.model.widget.WidgetValidation
import com.yusuaois.stillalive.core.pluginapi.AccessDeniedException
import com.yusuaois.stillalive.core.pluginapi.PluginContext
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.pluginapi.ReminderAction
import com.yusuaois.stillalive.core.pluginapi.ReminderContent
import com.yusuaois.stillalive.core.pluginapi.ReminderRequest
import com.yusuaois.stillalive.core.pluginapi.Trigger
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/** A refused `sa.*` call; [kind] selects the JS error type (permission → SaPermissionError, …). */
internal class BridgeException(val kind: String, message: String) : Exception(message)

/**
 * Kotlin side of `sa.*` for one running script: checks granted capabilities, the namespace `user.<id>` and limits,
 * then calls the access-controlled [PluginContext], which checks namespaces and data scopes again.
 * Refusals are written to the script log.
 */
internal class ScriptBridge(
    private val script: ScriptManifest,
    granted: Set<ScriptCapability>,
    private val ctx: PluginContext,
    private val logSink: (ScriptLogLevel, String) -> Unit,
) : SandboxHost {
    private val capabilities: Set<ScriptCapability> = script.capabilities intersect granted
    private val ns = script.namespace
    private val emitted = ArrayDeque<Long>()

    override fun now(): Long = ctx.clock.now()

    override fun log(level: ScriptLogLevel, message: String) = logSink(level, message)

    override suspend fun call(method: String, argsJson: String?): String {
        val response = try {
            val args = argsJson?.let { ModelJson.parseToJsonElement(it) } ?: JsonNull
            ok(dispatch(method, args))
        } catch (e: CancellationException) {
            throw e
        } catch (e: BridgeException) {
            refused(method, e.kind, e.message.orEmpty())
        } catch (e: AccessDeniedException) {
            refused(method, PERMISSION, e.message.orEmpty())
        } catch (e: IllegalArgumentException) {
            refused(method, VALIDATION, e.message.orEmpty())
        } catch (e: Exception) {
            refused(method, ERROR, e.toString())
        }
        return ModelJson.encodeToString(JsonObject.serializer(), response)
    }

    private suspend fun dispatch(method: String, args: JsonElement): JsonElement = when (method) {
        "data.query" -> query(args.obj())
        "data.latest" -> latest(args.obj().text("metric"))
        "data.events" -> events(args.obj())
        "data.posture" -> posture()
        "data.state" -> state(args.obj().text("state"))
        "metrics.define" -> need(ScriptCapability.MetricsWrite, method) { define(args.obj()) }
        "metrics.push" -> need(ScriptCapability.MetricsWrite, method) { push(args.obj()) }
        "events.emit" -> need(ScriptCapability.EventsEmit, method) { emit(args.obj()) }
        "ui.widget" -> need(ScriptCapability.Widgets, method) { widget(args.obj()) }
        "ui.removeWidget" -> need(ScriptCapability.Widgets, method) { ctx.widgets.remove(widgetId(args.obj().text("id"))); JsonNull }
        "notify" -> need(ScriptCapability.Notify, method) { remind(args.obj(), immediately = true) }
        "reminders.schedule" -> need(ScriptCapability.Notify, method) { remind(args.obj(), immediately = false) }
        "reminders.cancel" -> need(ScriptCapability.Notify, method) { ctx.reminders.cancel(reminderKey(args.obj().text("key"))); JsonNull }
        "storage.get" -> need(ScriptCapability.Storage, method) { storage()[storageKey(args.obj().text("key"))] ?: JsonNull }
        "storage.set" -> need(ScriptCapability.Storage, method) { storageSet(args.obj()) }
        else -> throw BridgeException(VALIDATION, "Unknown function sa.$method")
    }

    private suspend fun query(args: JsonObject): JsonElement {
        val q = ModelJson.decodeFromJsonElement(MetricQuery.serializer(), args)
        readable(q.metric.value, "sa.data.query")
        return ModelJson.encodeToJsonElement(MetricSeries.serializer(), ctx.data.query(q))
    }

    private suspend fun latest(metric: String?): JsonElement {
        val id = MetricId(metric ?: throw BridgeException(VALIDATION, "sa.data.latest needs a metric ID"))
        readable(id.value, "sa.data.latest")
        val descriptor = ctx.data.catalog().metric(id) ?: throw BridgeException(VALIDATION, "Unknown metric $id")
        val q = if (Aggregation.LAST in descriptor.aggregations) MetricQuery(id, TimeRange.Last(30.days), agg = Aggregation.LAST) else MetricQuery(id, TimeRange.Today)
        return ctx.data.query(q).value?.let(::JsonPrimitive) ?: JsonNull
    }

    private suspend fun events(args: JsonObject): JsonElement {
        val type = args.text("type") ?: throw BridgeException(VALIDATION, "sa.data.events needs a 'type'")
        val where = (args["where"] as? JsonObject)?.mapValues { (k, v) -> v as? JsonPrimitive ?: throw BridgeException(VALIDATION, "where.$k must be a plain value") }.orEmpty()
        val filter = EventFilter(type, where)
        readable(type.removeSuffix(".*") + if (filter.isPrefix) ".x" else "", "sa.data.events")
        val range = args.text("range")?.let(TimeRange::parse) ?: TimeRange.Today
        val limit = (args["limit"] as? JsonPrimitive)?.intOrNull?.coerceIn(1, ScriptLimits.MAX_QUERY_EVENTS) ?: 50
        return buildJsonArray {
            ctx.data.events(filter, range, limit).forEach { e ->
                add(buildJsonObject {
                    put("type", e.type.value)
                    put("at", e.at)
                    put("source", e.source.value)
                    put("payload", e.payload)
                })
            }
        }
    }

    private fun posture(): JsonElement {
        readable(POSTURE, "sa.data.posture")
        val p = ctx.data.posture().value
        return buildJsonObject {
            put("posture", p.posture.name)
            put("activity", p.activityClass.name)
            put("confidence", p.confidence.toDouble())
            put("since", p.since)
            put("sensing", p.sensing)
        }
    }

    private fun state(id: String?): JsonElement {
        val state = StateId(id ?: throw BridgeException(VALIDATION, "sa.data.state needs a state ID"))
        readable(state.value, "sa.data.state")
        val s = ctx.data.state(state).value
        return buildJsonObject {
            put("value", s.value)
            put("since", s.since)
            put("confidence", s.confidence?.toDouble())
        }
    }

    private suspend fun define(args: JsonObject): JsonElement {
        val errors = mutableListOf<String>()
        val metric = ScriptManifest.parseMetricObject(args, "sa.metrics.define", errors) ?: throw BridgeException(VALIDATION, errors.joinToString("; "))
        val descriptor = metric.descriptor(script)
        val own = ctx.data.catalog().metrics.filter { it.owner == script.pluginId }
        if (own.none { it.id == descriptor.id } && own.size >= ScriptLimits.MAX_METRICS) throw BridgeException(LIMIT, "At most ${ScriptLimits.MAX_METRICS} metrics per script")
        ctx.metrics.define(descriptor)
        return JsonPrimitive(descriptor.id.value)
    }

    private suspend fun push(args: JsonObject): JsonElement {
        val name = localName(args.text("id"), "metric")
        val id = MetricId("$ns.$name")
        ctx.data.catalog().metric(id) ?: throw BridgeException(VALIDATION, "Metric '$name' is not declared — declare it in manifest.metrics or with sa.metrics.define")
        val value = (args["value"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
            ?: throw BridgeException(VALIDATION, "sa.metrics.push needs a finite number as value")
        val at = (args["at"] as? JsonPrimitive)?.longOrNull
        if (at != null && at > ctx.clock.now()) throw BridgeException(VALIDATION, "A metric point cannot lie in the future")
        ctx.metrics.push(id, value, at)
        return JsonNull
    }

    private suspend fun emit(args: JsonObject): JsonElement {
        val name = localName(args.text("name"), "event")
        val payload = when (val p = args["payload"]) {
            null, JsonNull -> JsonObject(emptyMap())
            is JsonObject -> p
            else -> throw BridgeException(VALIDATION, "The payload of an event must be an object")
        }
        if (ModelJson.encodeToString(JsonObject.serializer(), payload).length > MAX_PAYLOAD_CHARS) throw BridgeException(LIMIT, "Event payloads are limited to ${MAX_PAYLOAD_CHARS / 1024} KB")
        val now = ctx.clock.now()
        while (emitted.isNotEmpty() && emitted.first() <= now - 60_000) emitted.removeFirst()
        if (emitted.size >= ScriptLimits.EVENTS_PER_MINUTE) throw BridgeException(LIMIT, "At most ${ScriptLimits.EVENTS_PER_MINUTE} events per minute")
        emitted.addLast(now)
        ctx.events.emit(EventType("$ns.$name"), payload)
        return JsonNull
    }

    private suspend fun widget(args: JsonObject): JsonElement {
        val spec = ModelJson.decodeFromJsonElement(WidgetSpec.serializer(), args)
        val parsed = when (val v = WidgetPresets.validate(spec, ctx.data.catalog())) {
            is WidgetValidation.Invalid -> throw BridgeException(VALIDATION, "Invalid widget '${spec.id}': ${v.errors.joinToString("; ")}")
            is WidgetValidation.Valid -> v.widget
        }
        parsed.bindings.values.flatten().forEach { b ->
            when (b) {
                is WidgetBinding.Metric -> readable(b.query.metric.value, "sa.ui.widget")
                is WidgetBinding.State -> readable(b.state.value, "sa.ui.widget")
                is WidgetBinding.Events -> readable(b.filter.type.removeSuffix(".*") + if (b.filter.isPrefix) ".x" else "", "sa.ui.widget")
            }
        }
        parsed.options.buttons.firstOrNull { it.action != RUN_ACTION }?.let { throw BridgeException(VALIDATION, "Buttons of a script widget can only run the script (action \"$RUN_ACTION\")") }
        val ids = ctx.widgets.ids()
        if (spec.id !in ids && ids.size >= ScriptLimits.MAX_WIDGETS) throw BridgeException(LIMIT, "At most ${ScriptLimits.MAX_WIDGETS} widgets per script")
        ctx.widgets.upsert(spec)
        return JsonNull
    }

    private suspend fun remind(args: JsonObject, immediately: Boolean): JsonElement {
        val title = args["title"]?.localized() ?: throw BridgeException(VALIDATION, "A notification needs a 'title'")
        val body = args["body"]?.localized() ?: script.name
        val priority = args.text("priority")?.let { p -> Priority.entries.firstOrNull { it.name.equals(p, ignoreCase = true) } ?: throw BridgeException(VALIDATION, "Unknown priority '$p' (low, normal, high)") }
            ?: Priority.NORMAL
        if (priority == Priority.CRITICAL) throw BridgeException(PERMISSION, "Scripts cannot send critical notifications")
        val key = args.text("key")?.let(::reminderKey) ?: DEFAULT_KEY
        val trigger = if (immediately) Trigger.Now else {
            val at = (args["at"] as? JsonPrimitive)?.longOrNull
            val delay = args.text("in")?.let(DurationText::parse)
            when {
                at != null -> Trigger.At(at)
                delay != null && delay.isPositive() -> Trigger.At(ctx.clock.now() + delay.inWholeMilliseconds)
                else -> throw BridgeException(VALIDATION, "sa.reminders.schedule needs 'at' (epoch ms) or 'in' (e.g. \"15m\")")
            }
        }
        ctx.reminders.schedule(
            ReminderRequest(
                key = key, category = "$ns.$CATEGORY", priority = priority, trigger = trigger,
                content = ReminderContent(title, body),
                actions = listOf(ReminderAction.Acknowledge("ok", LocalizedText.of("OK", "OK", "知道了"))),
                expiresAfter = 60.minutes,
            ),
        )
        return JsonPrimitive(key)
    }

    private suspend fun storage(): Map<String, JsonElement> = (ctx.storage.get(STORAGE_KEY) as? JsonObject) ?: emptyMap()

    private suspend fun storageSet(args: JsonObject): JsonElement {
        val key = storageKey(args.text("key"))
        val map = storage().toMutableMap()
        when (val value = args["value"]) {
            null, JsonNull -> map.remove(key)
            else -> map[key] = value
        }
        val stored = JsonObject(map)
        val size = ModelJson.encodeToString(JsonObject.serializer(), stored).encodeToByteArray().size
        if (size > ScriptLimits.STORAGE_BYTES) throw BridgeException(LIMIT, "Script storage is limited to ${ScriptLimits.STORAGE_BYTES / 1024} KB")
        ctx.storage.set(STORAGE_KEY, stored)
        return JsonNull
    }

    private inline fun need(capability: ScriptCapability, method: String, block: () -> JsonElement): JsonElement {
        if (capability !in capabilities) throw BridgeException(PERMISSION, "sa.$method needs the capability '${capability.text}' in manifest.capabilities")
        return block()
    }

    private fun readable(id: String, call: String) {
        if (id.startsWith("$ns.")) return
        if (capabilities.filterIsInstance<ScriptCapability.DataRead>().none { it.matches(id) }) {
            throw BridgeException(PERMISSION, "$call: reading $id needs the capability data.read:$id (or a prefix such as data.read:${id.substringBefore('.')}.*)")
        }
    }

    private fun localName(name: String?, what: String): String {
        if (name == null || !ScriptManifest.LOCAL_NAME.matches(name)) {
            throw BridgeException(PERMISSION, "The $what name '$name' is not allowed: scripts write only user.${script.id}.<name> with name [a-z][a-z0-9_]{0,47}")
        }
        return name
    }

    private fun widgetId(id: String?): String = id?.takeIf { WIDGET_ID.matches(it) } ?: throw BridgeException(VALIDATION, "Invalid widget id '$id'")
    private fun reminderKey(key: String?): String = key?.takeIf { KEY.matches(it) } ?: throw BridgeException(VALIDATION, "A reminder key must match [a-z0-9_-]{1,64}")
    private fun storageKey(key: String?): String = key?.takeIf { it.isNotEmpty() && it.length <= 64 } ?: throw BridgeException(VALIDATION, "A storage key must have 1 to 64 characters")

    private fun refused(method: String, kind: String, message: String): JsonObject {
        logSink(ScriptLogLevel.WARN, "sa.$method refused ($kind): $message")
        return buildJsonObject {
            put("ok", false)
            put("error", kind)
            put("message", message)
        }
    }

    private fun ok(value: JsonElement) = buildJsonObject {
        put("ok", true)
        put("value", value)
    }

    private fun JsonElement.obj(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())
    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonElement.localized(): LocalizedText? = runCatching { ModelJson.decodeFromJsonElement(LocalizedTextSerializer, this) }.getOrNull()

    companion object {
        const val PERMISSION = "permission"
        const val LIMIT = "limit"
        const val VALIDATION = "validation"
        const val ERROR = "error"
        const val RUN_ACTION = "run"
        const val CATEGORY = "notify"
        const val DEFAULT_KEY = "notify"
        const val STORAGE_KEY = "storage"
        private const val POSTURE = "core.activity.posture"
        private const val MAX_PAYLOAD_CHARS = 4 * 1024
        private val WIDGET_ID = Regex("^[a-z0-9][a-z0-9_-]{0,47}$")
        private val KEY = Regex("^[a-z0-9_-]{1,64}$")
    }
}

/** The catalog entry of a script metric: pushed points in the script's namespace. */
fun ScriptMetric.descriptor(script: ScriptManifest): MetricDescriptor = MetricDescriptor(
    id = MetricId("${script.namespace}.$id"),
    displayName = name,
    description = description ?: LocalizedText.of("Published by the script ${script.id}", "Vom Skript ${script.id} veröffentlicht", "由脚本 ${script.id} 发布"),
    unit = unit,
    valueType = when (unit) {
        Units.MILLISECOND, Units.SECOND -> ValueType.DURATION
        Units.EPOCH_MILLISECOND -> ValueType.TIMESTAMP
        Units.RATIO -> ValueType.RATIO
        Units.COUNT, Units.STEPS -> ValueType.COUNTER
        else -> ValueType.GAUGE
    },
    aggregations = aggregations,
    defaultAggregation = defaultAggregation,
    resolution = Resolution.PerEvent,
    source = MetricSource.Points,
    owner = script.pluginId,
)
