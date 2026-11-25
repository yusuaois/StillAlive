package com.yusuaois.stillalive.feature.activity

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.scripting.ScriptCheck
import com.yusuaois.stillalive.core.testing.TestRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/** A user script reads the activity plugin's states and metrics like any built-in data. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivityScriptTest {

    @Test
    fun `a script reads walking or still, the activity index and recent steps`() = runTest {
        val rt = TestRuntime(this, plugins = listOf(ActivityPluginFactory))
        val start = TestRuntime.at("2026-11-23T09:00")
        rt.startSynthetic(start)
        rt.session.hub.setState(ActivityIds.SENSING, "RUNNING", start)
        repeat(12 * 6) {
            val bucket = rt.clock.now()
            rt.advanceBy(5.seconds)
            rt.session.hub.pushPoint(MetricPoint(ActivityIds.STEPS, bucket, 10.0))
            runCurrent()
        }
        val source = """
            export const manifest = { id: "moves", name: "Moves", version: "1.0", capabilities: ["data.read:activity.*"], triggers: [] };
            export async function onTrigger(trigger) {
              console.log("motion", (await sa.data.state("activity.motion")).value);
              console.log("index", (await sa.data.state("activity.intensity")).value);
              const recent = await sa.data.query({ metric: "activity.recent_steps", range: "today", agg: "last" });
              console.log("recent", recent.value);
            }
        """.trimIndent()
        val manifest = (rt.scriptService.check(source) as ScriptCheck.Valid).manifest
        rt.scriptService.save(manifest, source, manifest.capabilities)
        runCurrent()
        rt.scriptService.runNow("moves")
        val printed = rt.scriptLogs.entries("moves").map { it.message }.reversed().filter { !it.startsWith("Started") }
        assertThat(printed).containsExactly("motion WALKING", "index MEDIUM", "recent 720").inOrder()
    }
}
