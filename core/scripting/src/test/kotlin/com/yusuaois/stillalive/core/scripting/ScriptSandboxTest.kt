package com.yusuaois.stillalive.core.scripting

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginhost.PluginState
import com.yusuaois.stillalive.core.runtime.scriptPluginId
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** Sandbox guarantees on the real plugin host, bridge and session, driven by virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScriptSandboxTest {

    private fun at(time: String) = TestRuntime.at("2026-11-21T$time")

    private suspend fun TestScope.runtime(): TestRuntime = TestRuntime(this).also { it.startSynthetic(at("09:00")) }

    private fun script(id: String, body: String, capabilities: String = "[]", triggers: String = "[]", extra: String = "") = """
        export const manifest = { id: "$id", name: "Test $id", version: "1.0", capabilities: $capabilities, triggers: $triggers$extra };
        export async function onTrigger(trigger) {
        $body
        }
    """.trimIndent()

    private suspend fun TestRuntime.install(source: String): ScriptManifest {
        val check = scriptService.check(source)
        assertThat(check).isInstanceOf(ScriptCheck.Valid::class.java)
        val manifest = (check as ScriptCheck.Valid).manifest
        scriptService.save(manifest, source, manifest.capabilities)
        scope.runCurrent()
        return manifest
    }

    private fun TestRuntime.state(id: String) = session.host.status(scriptPluginId(id))?.state
    /** The script log, newest first (as the app shows it). */
    private fun TestRuntime.log(id: String) = scriptLogs.entries(id).map { "${it.level}: ${it.message}" }

    /** What the script printed with console.log, in the order it ran. */
    private fun TestRuntime.printed(id: String) = log(id).reversed().filter { it.startsWith("INFO") && !it.startsWith("INFO: Started") }

    @Test
    fun `an infinite loop is interrupted within 2 s and the script becomes FAILED`() = runTest {
        val rt = runtime()
        rt.install(script("spin", "for (;;) {}"))
        assertThat(rt.state("spin")).isEqualTo(PluginState.RUNNING)

        val started = System.nanoTime()
        val result = rt.scriptService.runNow("spin")
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertThat(result).isInstanceOf(ActionResult.Failed::class.java)
        assertThat(elapsedMs).isLessThan(2_500)
        assertThat(rt.state("spin")).isEqualTo(PluginState.FAILED)
        assertThat(rt.log("spin").first()).contains("ran for more than 2000 ms")
    }

    @Test
    fun `a memory bomb hits the 16 MB limit`() = runTest {
        val rt = runtime()
        rt.install(script("bomb", "const chunks = []; for (;;) chunks.push(new Array(100000).fill(1.5));"))
        rt.scriptService.runNow("bomb")
        assertThat(rt.state("bomb")).isEqualTo(PluginState.FAILED)
        assertThat(rt.log("bomb").first()).contains("memory limit of 16 MB")
    }

    @Test
    fun `sa_notify without the notify capability throws SaPermissionError and is logged`() = runTest {
        val rt = runtime()
        rt.install(
            script(
                "polite",
                """
                try { await sa.notify({ title: "Hello" }); }
                catch (e) { console.log("caught", e.name, e instanceof SaPermissionError, e instanceof SaError); }
                """,
            ),
        )
        rt.scriptService.runNow("polite")
        assertThat(rt.state("polite")).isEqualTo(PluginState.RUNNING)
        val log = rt.log("polite")
        assertThat(log).contains("INFO: caught SaPermissionError true true")
        assertThat(log.any { it.startsWith("WARN: sa.notify refused (permission)") && "needs the capability 'notify'" in it }).isTrue()
        assertThat(rt.presenter.shown).isEmpty()

        rt.install(script("rude", "await sa.notify({ title: \"Hello\" });"))
        rt.scriptService.runNow("rude")
        assertThat(rt.state("rude")).isEqualTo(PluginState.FAILED)
        assertThat(rt.log("rude").first()).contains("SaPermissionError")
    }

    @Test
    fun `writes outside user_id are rejected`() = runTest {
        val rt = runtime()
        rt.install(
            script(
                "writer",
                """
                for (const attempt of [
                  () => sa.metrics.push("core.activity.steps", 5),
                  () => sa.metrics.push("../steps", 5),
                  () => sa.events.emit("core.session.started", {}),
                  () => sa.metrics.push("undeclared", 1),
                ]) {
                  try { await attempt(); console.log("allowed"); } catch (e) { console.log(e.name); }
                }
                await sa.metrics.push("score", 42);
                await sa.events.emit("done", { ok: true });
                """,
                capabilities = """["metrics.write", "events.emit"]""",
                extra = """, metrics: [{ id: "score", name: "Score", unit: "1" }]""",
            ),
        )
        rt.scriptService.runNow("writer")
        assertThat(rt.printed("writer"))
            .containsExactly("INFO: SaPermissionError", "INFO: SaPermissionError", "INFO: SaPermissionError", "INFO: SaValidationError").inOrder()
        val hub = rt.session.hub
        assertThat(hub.query(MetricQuery(MetricId("user.writer.score"), TimeRange.Today)).value).isEqualTo(42.0)
        assertThat(hub.query(MetricQuery(MetricId("core.activity.steps"), TimeRange.Today)).value).isEqualTo(0.0)
        assertThat(rt.events("user.writer.done")).hasSize(1)
        assertThat(rt.events("core.session.started").none { it.source == scriptPluginId("writer") }).isTrue()
    }

    @Test
    fun `reads outside the data_read scopes are rejected`() = runTest {
        val rt = runtime()
        rt.install(
            script(
                "reader",
                """
                const steps = await sa.data.query({ metric: "core.activity.steps", range: "today" });
                console.log("steps", steps.value);
                for (const attempt of [
                  () => sa.data.query({ metric: "core.reminder.fired_count", range: "today" }),
                  () => sa.data.events({ type: "core.reminder.*" }),
                  () => sa.data.posture(),
                ]) {
                  try { await attempt(); console.log("allowed"); } catch (e) { console.log(e.name); }
                }
                """,
                capabilities = """["data.read:core.activity.*"]""",
            ),
        )
        rt.scriptService.runNow("reader")
        assertThat(rt.printed("reader"))
            .containsExactly("INFO: steps 0", "INFO: SaPermissionError", "INFO: SaPermissionError", "INFO: allowed").inOrder()
    }

    @Test
    fun `import is rejected, statically and dynamically`() = runTest {
        val rt = runtime()
        val static = rt.scriptService.check("import { x } from \"network\";\n" + script("importer", "return x;"))
        assertThat(static).isInstanceOf(ScriptCheck.Invalid::class.java)
        assertThat((static as ScriptCheck.Invalid).problems.single().message).contains("Imports are not allowed in scripts ('network')")

        rt.install(script("dynamic", "const m = await import(\"fs\");"))
        rt.scriptService.runNow("dynamic")
        assertThat(rt.state("dynamic")).isEqualTo(PluginState.FAILED)
        assertThat(rt.log("dynamic").first()).contains("Imports are not allowed in scripts ('fs')")
    }

    @Test
    fun `Date follows the virtual clock`() = runTest {
        val rt = runtime()
        rt.install(script("clock", "console.log(Date.now(), new Date().getTime(), sa.now(), trigger.at);"))
        rt.scriptService.runNow("clock")
        val nine = at("09:00")
        assertThat(rt.log("clock").first()).isEqualTo("INFO: $nine $nine $nine $nine")

        rt.advanceBy(1.hours)
        rt.scriptService.runNow("clock")
        val ten = at("10:00")
        assertThat(rt.log("clock").first()).isEqualTo("INFO: $ten $ten $ten $ten")
    }

    @Test
    fun `every triggers follow the session clock and the checker reports problems with line numbers`() = runTest {
        val rt = runtime()
        rt.install(
            script(
                "ticker",
                """
                const runs = ((await sa.storage.get("runs")) ?? 0) + 1;
                await sa.storage.set("runs", runs);
                console.log("run", runs, trigger.type, new Date(trigger.at).toISOString());
                """,
                capabilities = """["storage"]""", triggers = """[{ every: "10m" }]""",
            ),
        )
        rt.advanceBy(1.hours, step = 1.minutes)
        val runs = rt.log("ticker").filter { "run " in it }
        assertThat(runs).hasSize(7)
        assertThat(runs.first()).isEqualTo("INFO: run 7 every 2026-11-21T09:00:00.000Z")
        assertThat(runs.last()).isEqualTo("INFO: run 1 every 2026-11-21T08:00:00.000Z")

        val broken = rt.scriptService.check("export const manifest = {\n  id: \"x\",\n  version: ;\n};")
        val problem = (broken as ScriptCheck.Invalid).problems.single()
        assertThat(problem.message).startsWith("SyntaxError")
        assertThat(problem.line).isEqualTo(3)

        val badManifest = rt.scriptService.check(script("Bad Id", "", capabilities = """["camera"]""", triggers = """[{ every: "10s" }]"""))
        assertThat((badManifest as ScriptCheck.Invalid).problems.map { it.message }).containsAtLeast(
            "manifest.id must match [a-z][a-z0-9_]{0,31}, e.g. \"focus_breaks\"",
            "Trigger 1: 'every' needs a duration of at least 1m (e.g. \"10m\", \"1h\")",
        )
        assertThat(badManifest.problems.any { "Unknown capability \"camera\"" in it.message }).isTrue()
    }
}
