package com.yusuaois.stillalive.core.scripting

import kotlinx.coroutines.CoroutineDispatcher

data class ScriptProblem(val message: String, val line: Int? = null)

/** Result of checking a script before it is saved, imported or started. */
sealed interface ScriptCheck {
    data class Valid(val manifest: ScriptManifest) : ScriptCheck
    data class Invalid(val problems: List<ScriptProblem>) : ScriptCheck
}

/**
 * Checks syntax, the `manifest` export and the `onTrigger` handler of a script. The module's top-level code runs in a
 * sandbox with the usual limits but without any capability: every `sa.*` call is refused.
 */
class ScriptChecker(private val thread: CoroutineDispatcher, private val now: () -> Long) {

    suspend fun check(source: String): ScriptCheck {
        if (source.isBlank()) return invalid("The script is empty")
        val host = object : SandboxHost {
            override fun now(): Long = this@ScriptChecker.now()
            override fun log(level: ScriptLogLevel, message: String) = Unit
            override suspend fun call(method: String, argsJson: String?): String =
                """{"ok":false,"error":"permission","message":"sa.$method is not available while the script is checked"}"""
        }
        val box = try {
            ScriptSandbox.create(thread, host)
        } catch (e: ScriptError) {
            return invalid(e.message ?: e.toString())
        }
        try {
            val manifest = try {
                box.load(source)
            } catch (e: ScriptError) {
                return ScriptCheck.Invalid(listOf(ScriptProblem(e.message ?: e.toString(), e.line)))
            }
            return when (val parsed = ScriptManifest.parse(manifest)) {
                is ScriptManifestResult.Invalid -> ScriptCheck.Invalid(parsed.errors.map { ScriptProblem(it) })
                is ScriptManifestResult.Valid ->
                    if (box.hasTriggerHandler()) ScriptCheck.Valid(parsed.manifest)
                    else invalid("The script must export a function onTrigger(trigger)")
            }
        } finally {
            box.close()
        }
    }

    private fun invalid(message: String) = ScriptCheck.Invalid(listOf(ScriptProblem(message)))
}
