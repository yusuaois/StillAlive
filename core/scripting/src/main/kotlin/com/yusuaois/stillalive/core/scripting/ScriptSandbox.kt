package com.yusuaois.stillalive.core.scripting

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.QuickJsInterruptedException
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import com.dokar.quickjs.moduleLoader
import com.yusuaois.stillalive.core.model.json.ModelJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.cancellation.CancellationException

/** What the sandbox may call on the host side (implemented by [ScriptBridge] and by the checker). */
interface SandboxHost {
    /** Session time in epoch ms — `Date.now()`, `new Date()` and `sa.now()` inside the script. */
    fun now(): Long

    fun log(level: ScriptLogLevel, message: String)

    /** One `sa.*` call with the arguments as JSON; returns `{"ok": true, "value": …}` or `{"ok": false, "error": …}`. */
    suspend fun call(method: String, argsJson: String?): String
}

/** Failure of a script, classified by exception type, never by the text of an interrupt. */
sealed class ScriptError(message: String, val line: Int? = null) : Exception(message) {
    class Timeout(limitMs: Long) : ScriptError("The script ran for more than $limitMs ms and was stopped")
    class OutOfMemory : ScriptError("The script exceeded its memory limit of ${ScriptLimits.MEMORY_BYTES / (1024 * 1024)} MB")
    class ImportDenied(detail: String) : ScriptError("Imports are not allowed in scripts ($detail)")
    class Syntax(message: String, line: Int?) : ScriptError(message, line)

    /** An exception the script threw or did not catch, e.g. `SaPermissionError: …` or `TypeError: …`. */
    class Thrown(message: String, val stack: String?, line: Int?) : ScriptError(message, line)

    class Engine(cause: Throwable) : ScriptError("Script engine error: $cause")
}

/**
 * One QuickJS runtime per script: no `std`/`os`, every `import` rejected, globals `sa` and `console` from [PRELUDE],
 * `Date` bound to the session clock, memory and stack limits and a wall-time limit per evaluation.
 * Everything runs on [thread].
 */
class ScriptSandbox private constructor(private val js: QuickJs, private val thread: CoroutineDispatcher) {

    /** Evaluates the module: top-level code runs, the exports become reachable; returns the `manifest` export as JSON. */
    suspend fun load(source: String): JsonElement? = guarded {
        if (source.length > ScriptLimits.MAX_SOURCE_CHARS) throw ScriptError.Syntax("The script is longer than ${ScriptLimits.MAX_SOURCE_CHARS / 1024} KB", null)
        js.addModule(MODULE, source)
        js.evaluate<Any?>("import * as script from '$MODULE'; globalThis.$EXPORTS = script;", "load.js", true)
        js.evaluate<String?>("JSON.stringify(globalThis.$EXPORTS.manifest ?? null)", "manifest.js", false)
            ?.let { ModelJson.parseToJsonElement(it) }
    }

    suspend fun hasTriggerHandler(): Boolean = guarded {
        js.evaluate<Boolean>("typeof globalThis.$EXPORTS.onTrigger === 'function'", "check.js", false)
    }

    /** `await onTrigger(trigger)`; returns what the script returned, as JSON. */
    suspend fun invoke(trigger: JsonObject): JsonElement? = guarded {
        val argument = ModelJson.encodeToString(JsonObject.serializer(), trigger)
        js.evaluate<String?>("JSON.stringify((await globalThis.$EXPORTS.onTrigger($argument)) ?? null)", "trigger.js", false)
            ?.let { ModelJson.parseToJsonElement(it) }
    }

    suspend fun close() = withContext(thread) { if (!js.isClosed) js.close() }

    private suspend fun <T> guarded(block: suspend () -> T): T = withContext(thread) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw classify(e)
        }
    }

    companion object {
        private const val MODULE = "script"
        private const val EXPORTS = "__sa_exports"
        private const val IMPORT_DENIED = "Imports are not allowed in scripts"

        suspend fun create(thread: CoroutineDispatcher, host: SandboxHost): ScriptSandbox = withContext(thread) {
            val loader = moduleLoader { load { name -> throw IllegalArgumentException("$IMPORT_DENIED ('$name')") } }
            val js = QuickJs.create(thread, loader)
            try {
                js.memoryLimit = ScriptLimits.MEMORY_BYTES
                js.maxStackSize = ScriptLimits.STACK_BYTES
                js.evaluationTimeoutMillis = ScriptLimits.TIMEOUT_MS
                js.function("__sa_now") { _ -> host.now().toDouble() }
                js.function("__sa_log") { args ->
                    host.log(ScriptLogLevel.parse(args.getOrNull(0) as? String), (args.getOrNull(1) as? String).orEmpty().take(MAX_LOG_CHARS))
                    null
                }
                js.asyncFunction("__sa_call") { args -> host.call(args[0] as String, args.getOrNull(1) as? String) }
                js.evaluate<Any?>(PRELUDE, "prelude.js", false)
            } catch (e: Throwable) {
                js.close()
                if (e is CancellationException) throw e
                throw classify(e)
            }
            ScriptSandbox(js, thread)
        }

        private const val MAX_LOG_CHARS = 2_000

        internal fun classify(e: Throwable): ScriptError {
            val message = e.message.orEmpty()
            return when {
                e is ScriptError -> e
                e is QuickJsInterruptedException -> ScriptError.Timeout(ScriptLimits.TIMEOUT_MS)
                IMPORT_DENIED in message -> ScriptError.ImportDenied(Regex("'[^']*'").find(message)?.value ?: "import")
                e is QuickJsException && message.contains("out of memory", ignoreCase = true) -> ScriptError.OutOfMemory()
                e is QuickJsException && message.startsWith("SyntaxError") -> ScriptError.Syntax(message, e.lineNumber)
                e is QuickJsException -> ScriptError.Thrown(message, e.stack, e.lineNumber)
                else -> ScriptError.Engine(e)
            }
        }

        val PRELUDE: String = """
            (() => {
              const hostCall = globalThis.__sa_call, hostNow = globalThis.__sa_now, hostLog = globalThis.__sa_log;
              delete globalThis.__sa_call; delete globalThis.__sa_now; delete globalThis.__sa_log;

              class SaError extends Error { constructor(message) { super(message); this.name = "SaError"; } }
              class SaPermissionError extends SaError { constructor(message) { super(message); this.name = "SaPermissionError"; } }
              class SaLimitError extends SaError { constructor(message) { super(message); this.name = "SaLimitError"; } }
              class SaValidationError extends SaError { constructor(message) { super(message); this.name = "SaValidationError"; } }
              const errorTypes = { permission: SaPermissionError, limit: SaLimitError, validation: SaValidationError };

              async function call(method, args) {
                const response = JSON.parse(await hostCall(method, args === undefined ? null : JSON.stringify(args)));
                if (response.ok) return response.value;
                const ErrorType = errorTypes[response.error] || SaError;
                throw new ErrorType(response.message);
              }
              const show = (value) => {
                if (typeof value === "string") return value;
                if (value instanceof Error) return value.name + ": " + value.message;
                try { return JSON.stringify(value); } catch (e) { return String(value); }
              };
              const logger = (level) => (...values) => hostLog(level, values.map(show).join(" "));

              const sa = Object.freeze({
                data: Object.freeze({
                  query: (query) => call("data.query", query),
                  latest: (metric) => call("data.latest", { metric }),
                  events: (filter) => call("data.events", filter),
                  posture: () => call("data.posture"),
                  state: (state) => call("data.state", { state }),
                }),
                metrics: Object.freeze({
                  define: (metric) => call("metrics.define", metric),
                  push: (id, value, at) => call("metrics.push", { id, value, at }),
                }),
                events: Object.freeze({ emit: (name, payload) => call("events.emit", { name, payload }) }),
                ui: Object.freeze({
                  widget: (spec) => call("ui.widget", spec),
                  removeWidget: (id) => call("ui.removeWidget", { id }),
                }),
                notify: (notification) => call("notify", notification),
                reminders: Object.freeze({
                  schedule: (reminder) => call("reminders.schedule", reminder),
                  cancel: (key) => call("reminders.cancel", { key }),
                }),
                storage: Object.freeze({
                  get: (key) => call("storage.get", { key }),
                  set: (key, value) => call("storage.set", { key, value }),
                }),
                log: logger("info"),
                now: () => hostNow(),
              });

              const RealDate = Date;
              class SessionDate extends RealDate {
                constructor(...args) { if (args.length === 0) super(hostNow()); else super(...args); }
                static now() { return hostNow(); }
              }
              RealDate.now = () => hostNow();

              const constant = (value) => ({ value, enumerable: false, configurable: false, writable: false });
              Object.defineProperties(globalThis, {
                sa: constant(sa),
                console: constant(Object.freeze({ log: logger("info"), info: logger("info"), debug: logger("info"), warn: logger("warn"), error: logger("error") })),
                SaError: constant(SaError),
                SaPermissionError: constant(SaPermissionError),
                SaLimitError: constant(SaLimitError),
                SaValidationError: constant(SaValidationError),
                Date: constant(SessionDate),
              });
            })();
        """.trimIndent()
    }
}

enum class ScriptLogLevel {
    INFO, WARN, ERROR;

    companion object {
        fun parse(text: String?): ScriptLogLevel = entries.firstOrNull { it.name.equals(text, ignoreCase = true) } ?: INFO
    }
}
