package com.yusuaois.stillalive.core.database

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.scripting.ScriptLimits
import com.yusuaois.stillalive.core.scripting.ScriptLogEntry
import com.yusuaois.stillalive.core.scripting.ScriptLogLevel
import com.yusuaois.stillalive.core.scripting.ScriptRecord
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConfigStoresTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ConfigDatabase::class.java).allowMainThreadQueries().build()

    @After
    fun close() = db.close()

    private fun widget(id: String) = WidgetSpec(id = id, preset = "kpi", title = LocalizedText.verbatim(id))

    @Test
    fun `dashboard layout keeps order, seeds once and survives a reopen of the store`() = runTest {
        val store = RoomDashboardStore(db, backgroundScope)
        store.awaitReady()
        val sedentary = PluginId("sedentary")
        val hydration = PluginId("hydration")
        assertThat(store.markSeeded(sedentary, "a")).isTrue()
        assertThat(store.markSeeded(sedentary, "a")).isFalse()
        assertThat(store.markSeeded(sedentary, "c")).isTrue()
        store.upsert(sedentary, widget("a"))
        store.upsert(hydration, widget("b"))
        store.upsert(sedentary, widget("c"))
        store.upsert(sedentary, widget("a").copy(span = 2))
        store.move(sedentary, "c", 0)
        store.remove(hydration, "b")

        val reopened = RoomDashboardStore(db, backgroundScope)
        reopened.awaitReady()
        val layout = reopened.entries.first { it.size == 2 }
        assertThat(layout.map { it.owner.value to it.spec.id }).containsExactly("sedentary" to "c", "sedentary" to "a").inOrder()
        assertThat(layout.map { it.position }).containsExactly(0, 1).inOrder()
        assertThat(layout[1].spec.span).isEqualTo(2)
    }

    @Test
    fun `an owner seeded by an older version keeps its removed defaults away but gets new ones once`() = runTest {
        db.openHelper.writableDatabase.execSQL("INSERT INTO dashboard_seeded (owner) VALUES ('hydration')")
        val store = RoomDashboardStore(db, backgroundScope)
        store.awaitReady()
        val hydration = PluginId("hydration")
        assertThat(store.markSeeded(hydration, "hydration-next")).isFalse()
        assertThat(store.markSeeded(hydration, "hydration-records")).isTrue()
        assertThat(store.markSeeded(hydration, "hydration-records")).isFalse()
        assertThat(store.markSeeded(PluginId("activity"), "activity-steps")).isTrue()
    }

    @Test
    fun `plugin enablement is persisted`() = runTest {
        val store = RoomPluginEnablementStore(db, backgroundScope)
        store.awaitReady()
        store.set(PluginId("hydration"), false)
        assertThat(store.enabled.first { it.isNotEmpty() }).containsExactly(PluginId("hydration"), false)
    }

    @Test
    fun `scripts keep source and granted capabilities, the log is a ring buffer`() = runTest {
        val scripts = RoomScriptStore(db, backgroundScope)
        scripts.save(ScriptRecord("focus", "export const manifest = {};", setOf("notify", "data.read:sedentary.*"), 1L))
        scripts.save(ScriptRecord("trend", "// v1", emptySet(), 2L))
        scripts.save(ScriptRecord("trend", "// v2", setOf("widgets"), 3L))
        scripts.delete("focus")
        val saved = scripts.scripts.first { it.size == 1 && it.single().source == "// v2" }.single()
        assertThat(saved.granted).containsExactly("widgets")

        val logs = RoomScriptLogStore(db, backgroundScope, kotlinx.coroutines.Dispatchers.Unconfined)
        repeat(ScriptLimits.LOG_ENTRIES + 20) { i -> logs.append("trend", ScriptLogEntry(i.toLong(), ScriptLogLevel.INFO, "line $i", demo = i % 2 == 0)) }
        val entries = logs.observe("trend").first { it.size == ScriptLimits.LOG_ENTRIES && it.first().message == "line ${ScriptLimits.LOG_ENTRIES + 19}" }
        assertThat(entries.last().message).isEqualTo("line 20")
        logs.clear("trend")
        assertThat(logs.observe("trend").first()).isEmpty()
    }

    @Test
    fun `settings are stored per owner as JSON literals`() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { folder.newFile("settings.preferences_pb").also { it.delete() } }
        val store = DataStoreSettingsStore(dataStore)
        store.set(PluginId.CORE, "quiet_start", JsonPrimitive("21:30"))
        store.set(PluginId("sedentary"), "threshold", JsonPrimitive(2_700_000L))
        store.set(PluginId("sedentary"), "enabled_flag", JsonPrimitive(true))
        assertThat(store.observe(PluginId.CORE).first()).containsExactly("quiet_start", JsonPrimitive("21:30"))
        assertThat(store.observe(PluginId("sedentary")).first())
            .containsExactly("threshold", JsonPrimitive(2_700_000L), "enabled_flag", JsonPrimitive(true))
        store.set(PluginId("sedentary"), "threshold", null)
        assertThat(store.observe(PluginId("sedentary")).first().keys).containsExactly("enabled_flag")
    }
}
