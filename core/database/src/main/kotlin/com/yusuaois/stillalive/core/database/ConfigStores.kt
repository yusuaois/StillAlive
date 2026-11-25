package com.yusuaois.stillalive.core.database

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.json.ModelJson
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.pluginhost.DashboardEntry
import com.yusuaois.stillalive.core.pluginhost.DashboardStore
import com.yusuaois.stillalive.core.pluginhost.PluginEnablementStore
import com.yusuaois.stillalive.core.pluginhost.SettingsStore
import com.yusuaois.stillalive.core.scripting.ScriptLimits
import com.yusuaois.stillalive.core.scripting.ScriptLogEntry
import com.yusuaois.stillalive.core.scripting.ScriptLogLevel
import com.yusuaois.stillalive.core.scripting.ScriptLogStore
import com.yusuaois.stillalive.core.scripting.ScriptRecord
import com.yusuaois.stillalive.core.scripting.ScriptStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** Dashboard layout in `config.db` (realm-independent). */
class RoomDashboardStore(private val db: ConfigDatabase, scope: CoroutineScope) : DashboardStore {
    private val ready = CompletableDeferred<Unit>()

    override val entries: StateFlow<List<DashboardEntry>> = db.dashboard().observe()
        .map { rows -> rows.map { DashboardEntry(PluginId(it.owner), ModelJson.decodeFromString(WidgetSpec.serializer(), it.spec), it.position) } }
        .onEach { ready.complete(Unit) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Completes once the layout has been read from the database. */
    suspend fun awaitReady() = ready.await()

    override suspend fun upsert(owner: PluginId, spec: WidgetSpec) = db.dashboard().update { rows ->
        val json = ModelJson.encodeToString(WidgetSpec.serializer(), spec)
        val index = rows.indexOfFirst { it.owner == owner.value && it.widgetId == spec.id }
        if (index >= 0) rows.toMutableList().also { it[index] = it[index].copy(spec = json) }
        else rows + WidgetEntity(owner.value, spec.id, rows.size, json)
    }

    override suspend fun remove(owner: PluginId, widgetId: String) =
        db.dashboard().update { rows -> rows.filterNot { it.owner == owner.value && it.widgetId == widgetId } }

    override suspend fun removeAll(owner: PluginId) = db.dashboard().update { rows -> rows.filterNot { it.owner == owner.value } }

    override suspend fun move(owner: PluginId, widgetId: String, toPosition: Int) = db.dashboard().update { rows ->
        val entry = rows.firstOrNull { it.owner == owner.value && it.widgetId == widgetId } ?: return@update rows
        val rest = rows - entry
        rest.toMutableList().also { it.add(toPosition.coerceIn(0, rest.size), entry) }
    }

    override suspend fun markSeeded(owner: PluginId, widgetId: String): Boolean = db.dashboard().markSeeded(owner.value, widgetId)
}

/** Saved user scripts in `config.db`. */
class RoomScriptStore(private val db: ConfigDatabase, scope: CoroutineScope) : ScriptStore {
    private val ready = CompletableDeferred<Unit>()

    override val scripts: StateFlow<List<ScriptRecord>> = db.scripts().observe()
        .map { rows -> rows.map { ScriptRecord(it.id, it.source, ModelJson.decodeFromString<List<String>>(it.granted).toSet(), it.updatedAt) } }
        .onEach { ready.complete(Unit) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Completes once the scripts have been read (the LIVE session installs them at start). */
    suspend fun awaitReady() = ready.await()

    override suspend fun save(record: ScriptRecord) =
        db.scripts().upsert(ScriptEntity(record.id, record.source, ModelJson.encodeToString(record.granted.sorted()), record.updatedAt))

    override suspend fun delete(id: String) = db.scripts().delete(id)
}

/** Script logs in `config.db`: one ring buffer per script, written in order on one serial dispatcher. */
class RoomScriptLogStore(private val db: ConfigDatabase, private val scope: CoroutineScope, private val writer: CoroutineDispatcher) : ScriptLogStore {
    override fun observe(scriptId: String): Flow<List<ScriptLogEntry>> = db.scripts().observeLog(scriptId, ScriptLimits.LOG_ENTRIES)
        .map { rows -> rows.map { ScriptLogEntry(it.at, ScriptLogLevel.parse(it.level), it.message, it.demo) } }

    override fun append(scriptId: String, entry: ScriptLogEntry) {
        scope.launch(writer) {
            db.scripts().appendLog(ScriptLogRow(scriptId = scriptId, at = entry.at, level = entry.level.name, message = entry.message, demo = entry.demo), ScriptLimits.LOG_ENTRIES)
        }
    }

    override suspend fun clear(scriptId: String) = withContext(writer) { db.scripts().clearLog(scriptId) }
}

/** Which plugins the user has enabled, in `config.db`. */
class RoomPluginEnablementStore(private val db: ConfigDatabase, scope: CoroutineScope) : PluginEnablementStore {
    private val ready = CompletableDeferred<Unit>()

    override val enabled: StateFlow<Map<PluginId, Boolean>> = db.enablement().observe()
        .map { rows -> rows.associate { PluginId(it.plugin) to it.enabled } }
        .onEach { ready.complete(Unit) }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** Completes once the enablement has been read (start the LIVE session only afterwards). */
    suspend fun awaitReady() = ready.await()

    override suspend fun set(id: PluginId, enabled: Boolean) = db.enablement().upsert(EnablementEntity(id.value, enabled))
}

/** Core and plugin settings in DataStore Preferences: key `plugin.<owner>.<key>`, value = the setting's JSON literal. */
class DataStoreSettingsStore(private val dataStore: DataStore<Preferences>) : SettingsStore {
    override fun observe(owner: PluginId): Flow<Map<String, JsonPrimitive>> = dataStore.data.map { prefs ->
        val prefix = prefix(owner)
        prefs.asMap().mapNotNull { (key, value) ->
            if (!key.name.startsWith(prefix) || value !is String) return@mapNotNull null
            runCatching { key.name.removePrefix(prefix) to ModelJson.parseToJsonElement(value).jsonPrimitive }.getOrNull()
        }.toMap()
    }.distinctUntilChanged()

    override suspend fun set(owner: PluginId, key: String, value: JsonPrimitive?) {
        val prefKey = stringPreferencesKey(prefix(owner) + key)
        dataStore.edit { prefs -> if (value == null) prefs.remove(prefKey) else prefs[prefKey] = value.toString() }
    }

    private fun prefix(owner: PluginId) = "plugin.${owner.value}."
}
