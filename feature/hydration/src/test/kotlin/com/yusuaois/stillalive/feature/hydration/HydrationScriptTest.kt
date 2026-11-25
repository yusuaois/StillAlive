package com.yusuaois.stillalive.feature.hydration

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.runtime.scriptPluginId
import com.yusuaois.stillalive.core.scripting.ScriptCheck
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test

/** A user script reads the hydration KPIs like any built-in metric. */
@OptIn(ExperimentalCoroutinesApi::class)
class HydrationScriptTest {

    private fun at(time: String) = TestRuntime.at("2026-11-21T$time")

    @Test
    fun `a script reads completion, response rate, rounds, steps and the drinks`() = runTest {
        val rt = TestRuntime(this, plugins = listOf(HydrationPluginFactory))
        rt.settings.set(HydrationManifest.ID, HydrationSettings.MODE, JsonPrimitive(ReminderMode.STANDARD.name))
        rt.settings.set(com.yusuaois.stillalive.core.model.id.PluginId.CORE, "dnd_windows", JsonPrimitive("[]"))
        rt.startSynthetic(at("07:00"))
        rt.session.hub.pushPoint(MetricPoint(HydrationIds.STEPS, at("07:30"), 1_200.0))
        rt.advanceTo(at("08:10"))
        rt.session.host.invokeAction(HydrationManifest.ID, PluginAction("intake", buildJsonObject { put("ml", 500) }, ActionOrigin.WIDGET))
        rt.advanceTo(at("08:11"))

        val source = """
            export const manifest = { id: "kpis", name: "KPIs", version: "1.0", capabilities: ["data.read:hydration.*", "data.read:core.activity.*"], triggers: [] };
            export async function onTrigger(trigger) {
              const q = (metric) => sa.data.query({ metric, range: "today" }).then(r => r.value);
              console.log("progress", await q("hydration.progress"));
              console.log("response", await q("hydration.response_rate"));
              console.log("rounds", await q("hydration.rounds"));
              console.log("steps", await q("core.activity.steps"));
              const drinks = await sa.data.events({ type: "hydration.intake", range: "today" });
              console.log("drinks", drinks.length, drinks[0].payload.ml);
              const ends = await sa.data.events({ type: "hydration.round_ended", range: "today" });
              console.log("ended", ends[0].payload.reason);
            }
        """.trimIndent()
        val check = rt.scriptService.check(source)
        assertThat(check).isInstanceOf(ScriptCheck.Valid::class.java)
        val manifest = (check as ScriptCheck.Valid).manifest
        rt.scriptService.save(manifest, source, manifest.capabilities)
        runCurrent()
        rt.scriptService.runNow("kpis")
        val printed = rt.scriptLogs.entries("kpis").map { it.message }.reversed().filter { !it.startsWith("Started") }
        assertThat(printed).containsExactly("progress 0.25", "response 1", "rounds 1", "steps 1200", "drinks 1 500", "ended logged").inOrder()
        assertThat(rt.session.host.status(scriptPluginId("kpis"))).isNotNull()
    }
}
