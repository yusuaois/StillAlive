package com.yusuaois.stillalive

import com.yusuaois.stillalive.feature.hydration.HydrationSettings
import com.yusuaois.stillalive.feature.hydration.HydrationManifest
import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.runtime.timeline.postureTimeline
import com.yusuaois.stillalive.core.testing.TestRuntime
import com.yusuaois.stillalive.feature.hydration.HydrationPluginFactory
import com.yusuaois.stillalive.feature.sedentary.SedentaryPluginFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import kotlin.time.Duration.Companion.minutes

/** Sedentary and hydration reminders due within 10 min → one notification, two sets of outcome records. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReminderMergeTest {

    private fun at(time: String) = TestRuntime.at("2026-11-21T$time")

    @Test
    fun `sedentary and hydration reminders due within the merge window share one notification`() = runTest {
        val rt = TestRuntime(this, plugins = listOf(SedentaryPluginFactory, HydrationPluginFactory))
        rt.settings.set(HydrationManifest.ID, HydrationSettings.ADAPTIVE_TIMING, kotlinx.serialization.json.JsonPrimitive(false))
        rt.startSynthetic(at("07:00"))
        rt.play(postureTimeline(at("07:00")) { stand(70.minutes); sit(50.minutes) })

        val notification = rt.presenter.shown.single()
        assertThat(notification.title.english).isEqualTo("Time for a break")
        assertThat(notification.body.english).isEqualTo("Stand up, take a walk — and grab a glass of water.")
        assertThat(notification.reminderIds).hasSize(2)
        assertThat(notification.channel).isEqualTo("sedentary.break")

        val fired = rt.events("core.reminder.fired")
        assertThat(fired.map { it.payload.getValue("pluginId").jsonPrimitive.content }).containsExactly("sedentary", "hydration")
        assertThat(fired.map { it.at }.toSet()).containsExactly(at("08:55"))
        fired.forEach { e ->
            val partners = e.payload.getValue("mergedWith").jsonArray.map { it.jsonPrimitive.content }
            assertThat(partners).containsExactly(notification.reminderIds.single { it != e.payload.getValue("reminderId").jsonPrimitive.content })
        }
        assertThat(rt.events("core.reminder.shown")).hasSize(2)
    }
}
