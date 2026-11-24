package com.yusuaois.stillalive.core.notify

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.DndWindow
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.pluginapi.ReminderContent
import com.yusuaois.stillalive.core.pluginapi.ReminderRequest
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Duration.Companion.minutes

/** Do-Not-Disturb with several windows and weekdays. */
class DndPolicyTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val sleep = DndWindow("Sleep", "23:00", "07:00", listOf("MON", "TUE", "WED", "THU", "FRI"))
    private val meeting = DndWindow("Meeting", "10:00", "11:30", listOf("MON"))
    private val lab = DndWindow("Lab", "11:30", "13:00", listOf("MON"))

    // 2026-11-23 is a Monday
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun decide(now: Long, windows: List<DndWindow>, priority: Priority = Priority.NORMAL, expires: kotlin.time.Duration? = null): PolicyDecision {
        val request = ReminderRequest(key = "k", category = "test.c", priority = priority, content = ReminderContent(LocalizedText.verbatim("t"), LocalizedText.verbatim("b")), expiresAfter = expires)
        val candidate = DueReminder("r1", PluginId("test"), request, requestedAt = now, dueAt = now)
        val settings = ReminderPolicySettings(dnd = windows, minGapMs = 0, perCategoryPerHour = 100, mergeWindowMs = 0)
        return PolicyChain.standard().evaluate(candidate, PolicyContext(now, zone, settings, lastFiredAt = null, firedLastHour = emptyMap()))
    }

    @Test
    fun `a window applies only on its weekdays`() {
        assertThat(decide(at("2026-11-23T10:15"), listOf(meeting))).isEqualTo(PolicyDecision.DeferUntil(at("2026-11-23T11:30"), "quiet_hours"))
        assertThat(decide(at("2026-11-24T10:15"), listOf(meeting))).isEqualTo(PolicyDecision.Deliver)
    }

    @Test
    fun `an overnight window belongs to the day it starts on`() {
        assertThat(decide(at("2026-11-28T06:00"), listOf(sleep))).isEqualTo(PolicyDecision.DeferUntil(at("2026-11-28T07:00"), "quiet_hours"))
        assertThat(decide(at("2026-11-29T23:30"), listOf(sleep))).isEqualTo(PolicyDecision.Deliver)
        assertThat(decide(at("2026-11-30T06:00"), listOf(sleep))).isEqualTo(PolicyDecision.Deliver)
        assertThat(decide(at("2026-11-30T23:30"), listOf(sleep))).isEqualTo(PolicyDecision.DeferUntil(at("2026-12-01T07:00"), "quiet_hours"))
    }

    @Test
    fun `adjoining windows count as one quiet period, stale reminders are suppressed, critical ones pass`() {
        val windows = listOf(sleep, meeting, lab)
        assertThat(decide(at("2026-11-23T10:15"), windows)).isEqualTo(PolicyDecision.DeferUntil(at("2026-11-23T13:00"), "quiet_hours"))
        assertThat(decide(at("2026-11-23T10:15"), windows, expires = 60.minutes)).isEqualTo(PolicyDecision.Suppress("quiet_hours"))
        assertThat(decide(at("2026-11-23T10:15"), windows, priority = Priority.CRITICAL)).isEqualTo(PolicyDecision.Deliver)
        assertThat(decide(at("2026-11-23T13:00"), windows)).isEqualTo(PolicyDecision.Deliver)
        assertThat(decide(at("2026-11-23T10:15"), emptyList())).isEqualTo(PolicyDecision.Deliver)
    }

    @Test
    fun `windows are validated and round-trip as JSON`() {
        val json = DndWindow.encode(listOf(sleep, meeting))
        assertThat(DndWindow.decode(json)).containsExactly(sleep, meeting).inOrder()
        assertThat(DndWindow.decode("""[{"name":"x","start":"10:00","end":"10:00"}]""")).isNull()
        assertThat(DndWindow.decode("""[{"name":" ","start":"10:00","end":"11:00"}]""")).isNull()
        assertThat(DndWindow.decode("""[{"name":"x","start":"10:00","end":"11:00","days":["MOX"]}]""")).isNull()
        assertThat(DndWindow.decode("not json")).isNull()
        assertThat(DndWindow.decode("[]")).isEmpty()
    }
}
