package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.pluginhost.PluginStatus
import com.yusuaois.stillalive.core.scripting.BrokenScriptFactory
import com.yusuaois.stillalive.core.scripting.ScriptCapability
import com.yusuaois.stillalive.core.scripting.ScriptCheck
import com.yusuaois.stillalive.core.scripting.ScriptChecker
import com.yusuaois.stillalive.core.scripting.ScriptEnvironment
import com.yusuaois.stillalive.core.scripting.ScriptLogEntry
import com.yusuaois.stillalive.core.scripting.ScriptManifest
import com.yusuaois.stillalive.core.scripting.ScriptPluginFactory
import com.yusuaois.stillalive.core.scripting.ScriptProblem
import com.yusuaois.stillalive.core.scripting.ScriptRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** Plugin ID of a script (`user.<scriptId>`). */
fun scriptPluginId(scriptId: String): PluginId = PluginId("user.$scriptId")

/**
 * Keeps one session's plugin host in step with the stored scripts: new and changed scripts are checked in the sandbox
 * and (re)installed, deleted ones uninstalled. A script that no longer checks out runs as a FAILED plugin.
 */
internal class ScriptSync(private val session: RuntimeSession, env: RuntimeEnvironment) {
    private val installed = mutableMapOf<String, ScriptRecord>()
    private val checker = ScriptChecker(session.dispatchers.js) { session.clock.now() }
    private val scriptEnv = ScriptEnvironment(session.dispatchers.js, env.scriptLogs, demo = session.realm == Realm.REPLAY)

    suspend fun apply(records: List<ScriptRecord>) {
        val byId = records.associateBy { it.id }
        (installed.keys - byId.keys).forEach { id ->
            session.host.uninstall(scriptPluginId(id))
            installed.remove(id)
        }
        for (record in records) {
            if (installed[record.id] == record) continue
            val factory = when (val check = checker.check(record.source)) {
                is ScriptCheck.Valid ->
                    if (check.manifest.id == record.id) ScriptPluginFactory(record, check.manifest, scriptEnv)
                    else BrokenScriptFactory(record.id, listOf(ScriptProblem("manifest.id '${check.manifest.id}' differs from the saved script '${record.id}'")), scriptEnv)
                is ScriptCheck.Invalid -> BrokenScriptFactory(record.id, check.problems, scriptEnv)
            }
            session.host.install(factory)
            installed[record.id] = record
        }
    }
}

/**
 * What the Scripts pages need: check, save after the user confirmed the capabilities, delete, run now, enable and the
 * run log. Saved scripts are picked up by every running session through [ScriptSync].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScriptService(private val env: RuntimeEnvironment, private val controller: RuntimeController) {
    private val checker = ScriptChecker(env.dispatchers.js) { env.liveClock.now() }

    val scripts: StateFlow<List<ScriptRecord>> get() = env.scripts.scripts

    suspend fun check(source: String): ScriptCheck = checker.check(source)

    suspend fun save(manifest: ScriptManifest, source: String, granted: Set<ScriptCapability>) {
        env.scripts.save(ScriptRecord(manifest.id, source, granted.map { it.text }.toSet(), env.liveClock.now()))
    }

    /** Removes the script, its dashboard cards and its log; its recorded data stay in the stores. */
    suspend fun delete(scriptId: String) {
        env.scripts.delete(scriptId)
        env.dashboard.removeAll(scriptPluginId(scriptId))
        env.scriptLogs.clear(scriptId)
    }

    suspend fun runNow(scriptId: String): ActionResult {
        val host = controller.session.value?.host ?: return ActionResult.Failed("No session is running")
        return host.invokeAction(scriptPluginId(scriptId), PluginAction("run", origin = ActionOrigin.SCRIPT))
    }

    suspend fun setEnabled(scriptId: String, enabled: Boolean) {
        val host = controller.session.value?.host
        if (host != null) host.setEnabled(scriptPluginId(scriptId), enabled) else env.enablement.set(scriptPluginId(scriptId), enabled)
    }

    /** After a failure: start again (the user fixed the cause or wants another try). */
    suspend fun restart(scriptId: String) {
        controller.session.value?.host?.restart(scriptPluginId(scriptId))
    }

    fun status(scriptId: String): Flow<PluginStatus?> = controller.session.flatMapLatest { s ->
        s?.host?.plugins?.map { list -> list.firstOrNull { it.manifest.id == scriptPluginId(scriptId) } } ?: flowOf(null)
    }

    fun logs(scriptId: String): Flow<List<ScriptLogEntry>> = env.scriptLogs.observe(scriptId)

    suspend fun clearLog(scriptId: String) = env.scriptLogs.clear(scriptId)
}
