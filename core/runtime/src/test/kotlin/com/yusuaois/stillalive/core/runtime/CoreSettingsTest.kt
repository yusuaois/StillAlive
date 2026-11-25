package com.yusuaois.stillalive.core.runtime

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.DndWindow
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

class CoreSettingsTest {

    @Test
    fun `the default is one Sleep window 22-08 on every day`() {
        val policy = CoreSettings.policy(CoreSettings.defaults)
        assertThat(policy.dnd).containsExactly(DndWindow("Sleep", "22:00", "08:00"))
    }

    @Test
    fun `legacy quiet hours become the Sleep window until DND windows are stored`() {
        val legacy = mapOf(CoreSettings.LEGACY_QUIET_START to JsonPrimitive("23:00"), CoreSettings.LEGACY_QUIET_END to JsonPrimitive("06:30"))
        assertThat(CoreSettings.policy(CoreSettings.values(legacy)).dnd).containsExactly(DndWindow("Sleep", "23:00", "06:30"))
        val meeting = DndWindow("Meeting", "10:00", "11:30", listOf("MON"))
        val stored = legacy + (CoreSettings.DND_WINDOWS to JsonPrimitive(DndWindow.encode(listOf(meeting))))
        assertThat(CoreSettings.policy(CoreSettings.values(stored)).dnd).containsExactly(meeting)
        val none = legacy + (CoreSettings.DND_WINDOWS to JsonPrimitive("[]"))
        assertThat(CoreSettings.policy(CoreSettings.values(none)).dnd).isEmpty()
        val broken = mapOf(CoreSettings.DND_WINDOWS to JsonPrimitive("""[{"name":"x"}]"""))
        assertThat(CoreSettings.policy(CoreSettings.values(broken)).dnd).isEqualTo(CoreDefaults.DND_WINDOWS)
    }
}
