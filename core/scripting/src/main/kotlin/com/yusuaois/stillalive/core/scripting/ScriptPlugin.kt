package com.yusuaois.stillalive.core.scripting

import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.query.DurationText
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.ActionDescriptor
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginapi.CoreChannels
import com.yusuaois.stillalive.core.pluginapi.DataScope
import com.yusuaois.stillalive.core.pluginapi.PluginContext
import com.yusuaois.stillalive.core.pluginapi.PluginFactory
import com.yusuaois.stillalive.core.pluginapi.PluginKind
import com.yusuaois.stillalive.core.pluginapi.PluginManifest
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import com.yusuaois.stillalive.core.pluginapi.StillAlivePlugin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Thrown out of a script plugin so that the host marks it FAILED (the reason is in the script log). */
class ScriptFailedException(message: String) : RuntimeException(message)

/** Runtime of the script plugins of one session: the JS thread, the log and whether the session shows demo data. */
class ScriptEnvironment(val thread: CoroutineDispatcher, val logs: ScriptLogStore, val demo: Boolean)

/** The capabilities a stored script may use: what its manifest asks for and the user confirmed. */
fun ScriptRecord.grantedCapabilities(): Set<ScriptCapability> = granted.mapNotNull(ScriptCapability::parse).toSet()

/** Plugin manifest of a script: kind SCRIPT in the namespace `user.<id>`, limited to the granted capabilities. */
fun ScriptManifest.toPluginManifest(granted: Set<ScriptCapability>): PluginManifest {
    val effective = capabilities intersect granted
    return PluginManifest(
        id = pluginId,
        displayName = name,
        version = version,
        description = description ?: LocalizedText.of("User script", "Benutzerskript", "用户脚本"),
        kind = PluginKind.SCRIPT,
        dataAccess = effective.filterIsInstance<ScriptCapability.DataRead>().map { DataScope(it.pattern) }.toSet(),
        metrics = metrics.map { it.descriptor(this) },
        reminderCategories = if (ScriptCapability.Notify in effective) {
            listOf(
                ReminderCategory(
                    "$namespace.${ScriptBridge.CATEGORY}", name,
                    LocalizedText.of("Notifications of this script", "Benachrichtigungen dieses Skripts", "这个脚本的通知"), channel = CoreChannels.SCRIPT,
                ),
            )
        } else {
            emptyList()
        },
        actions = listOf(ActionDescriptor(ScriptBridge.RUN_ACTION, LocalizedText.of("Run now", "Jetzt ausführen", "立即运行"))),
    )
}

class ScriptPluginFactory(private val record: ScriptRecord, private val script: ScriptManifest, private val env: ScriptEnvironment) : PluginFactory {
    override val manifest: PluginManifest = script.toPluginManifest(record.grantedCapabilities())
    override fun create(): StillAlivePlugin = ScriptPlugin(record, script, env)
}

/** A stored script whose source no longer checks out: it shows up as FAILED with the reasons. */
class BrokenScriptFactory(scriptId: String, private val problems: List<ScriptProblem>, private val env: ScriptEnvironment) : PluginFactory {
    override val manifest: PluginManifest = PluginManifest(
        PluginId("user.$scriptId"), LocalizedText.verbatim(scriptId), "–", LocalizedText.of("User script", "Benutzerskript", "用户脚本"), PluginKind.SCRIPT,
    )

    override fun create(): StillAlivePlugin = object : StillAlivePlugin {
        override val manifest: PluginManifest = this@BrokenScriptFactory.manifest

        override suspend fun start(ctx: PluginContext) {
            val reason = problems.joinToString("; ") { p -> p.line?.let { "line $it: ${p.message}" } ?: p.message }
            env.logs.append(manifest.id.value.removePrefix("user."), ScriptLogEntry(ctx.clock.now(), ScriptLogLevel.ERROR, "Cannot start: $reason", env.demo))
            throw ScriptFailedException(reason)
        }
    }
}

/**
 * Runs one script: loads the module into its sandbox, wires the triggers (`every` on the session clock — once at start
 * and then at aligned ticks — `event` subscriptions, and the "run" action for "Run now") and serialises invocations.
 * Any uncaught exception, timeout or memory overrun ends in [ScriptFailedException], i.e. FAILED.
 */
internal class ScriptPlugin(private val record: ScriptRecord, private val script: ScriptManifest, private val env: ScriptEnvironment) : StillAlivePlugin {
    override val manifest: PluginManifest = script.toPluginManifest(record.grantedCapabilities())

    private val invocation = Mutex()
    private var sandbox: ScriptSandbox? = null
    private lateinit var ctx: PluginContext

    override suspend fun start(ctx: PluginContext) {
        this.ctx = ctx
        val bridge = ScriptBridge(script, record.grantedCapabilities(), ctx) { level, message -> log(level, message) }
        val box = ScriptSandbox.create(env.thread, bridge)
        sandbox = box
        ctx.scope.coroutineContext[Job]?.invokeOnCompletion { CoroutineScope(env.thread).launch { box.close() } }
        try {
            box.load(record.source)
        } catch (e: ScriptError) {
            fail(e, "loading")
        }
        ctx.actions.handle(ScriptBridge.RUN_ACTION) {
            run(trigger("manual"))
            ActionResult.Done
        }
        for (t in script.triggers) {
            when (t) {
                is ScriptTrigger.Every -> ctx.scope.launch {
                    val every = DurationText.format(t.period)
                    run(trigger("every") { put("every", every); put("catchUp", true) })
                    ctx.clock.ticks(t.period).collect { at -> run(trigger("every", at) { put("every", every) }) }
                }
                is ScriptTrigger.OnEvent -> ctx.scope.launch {
                    ctx.data.eventFlow(t.filter).collect { e -> run(trigger("event", e.at) { put("event", e.json()) }) }
                }
            }
        }
        log(ScriptLogLevel.INFO, "Started: version ${script.version}, ${script.triggers.size} trigger(s)")
    }

    override suspend fun stop() {
        sandbox?.close()
        sandbox = null
    }

    private suspend fun run(trigger: JsonObject) {
        invocation.withLock {
            val box = sandbox ?: return
            try {
                box.invoke(trigger)
            } catch (e: ScriptError) {
                fail(e, "trigger ${trigger["type"]}")
            }
        }
    }

    private suspend fun fail(e: ScriptError, during: String): Nothing {
        val where = e.line?.let { " (line $it)" } ?: ""
        val stack = (e as? ScriptError.Thrown)?.stack?.lineSequence()?.take(6)?.joinToString("\n")?.let { "\n$it" } ?: ""
        log(ScriptLogLevel.ERROR, "Failed during $during$where: ${e.message}$stack")
        sandbox?.close()
        sandbox = null
        throw ScriptFailedException(e.message ?: e.toString())
    }

    private fun log(level: ScriptLogLevel, message: String) =
        env.logs.append(script.id, ScriptLogEntry(ctx.clock.now(), level, message, env.demo))

    private fun trigger(type: String, at: Long = ctx.clock.now(), extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("type", type)
        put("at", at)
        extra()
    }

    private fun Event.json() = buildJsonObject {
        put("type", type.value)
        put("at", at)
        put("source", source.value)
        put("payload", payload)
    }
}

/** A stored script: its source and the capabilities the user confirmed (as capability texts). */
data class ScriptRecord(val id: String, val source: String, val granted: Set<String>, val updatedAt: Long)

data class ScriptLogEntry(val at: Long, val level: ScriptLogLevel, val message: String, val demo: Boolean = false)

/** Port: saved scripts (config database, realm-independent). */
interface ScriptStore {
    val scripts: StateFlow<List<ScriptRecord>>
    suspend fun save(record: ScriptRecord)
    suspend fun delete(id: String)
}

/** Port: the run log of each script — a ring buffer of [ScriptLimits.LOG_ENTRIES] entries, newest first. */
interface ScriptLogStore {
    fun observe(scriptId: String): Flow<List<ScriptLogEntry>>

    /** Appends an entry fire-and-forget; entries of one caller keep their order. */
    fun append(scriptId: String, entry: ScriptLogEntry)

    suspend fun clear(scriptId: String)
}

class InMemoryScriptStore : ScriptStore {
    private val state = MutableStateFlow<List<ScriptRecord>>(emptyList())
    override val scripts: StateFlow<List<ScriptRecord>> = state.asStateFlow()
    override suspend fun save(record: ScriptRecord) = state.update { list -> list.filterNot { it.id == record.id } + record }
    override suspend fun delete(id: String) = state.update { list -> list.filterNot { it.id == id } }
}

class InMemoryScriptLogStore : ScriptLogStore {
    private val state = MutableStateFlow<Map<String, List<ScriptLogEntry>>>(emptyMap())
    override fun observe(scriptId: String): Flow<List<ScriptLogEntry>> = state.map { it[scriptId].orEmpty() }
    override fun append(scriptId: String, entry: ScriptLogEntry) =
        state.update { all -> all + (scriptId to (listOf(entry) + all[scriptId].orEmpty()).take(ScriptLimits.LOG_ENTRIES)) }
    override suspend fun clear(scriptId: String) = state.update { it - scriptId }

    fun entries(scriptId: String): List<ScriptLogEntry> = state.value[scriptId].orEmpty()
}
