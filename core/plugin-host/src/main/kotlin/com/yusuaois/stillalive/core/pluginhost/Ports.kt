package com.yusuaois.stillalive.core.pluginhost

import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.pluginapi.KeyValueStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** Port: realm-independent settings of plugins and the core (DataStore in the app). */
interface SettingsStore {
    fun observe(owner: PluginId): Flow<Map<String, JsonPrimitive>>
    suspend fun set(owner: PluginId, key: String, value: JsonPrimitive?)
}

/** Port: private key-value data of a plugin in the current realm (Room in the app). */
fun interface KeyValueStoreFactory {
    fun forPlugin(owner: PluginId): KeyValueStore
}

/** A widget on the dashboard and who owns it. */
data class DashboardEntry(val owner: PluginId, val spec: WidgetSpec, val position: Int)

/** Port: the dashboard layout (config database, realm-independent). */
interface DashboardStore {
    val entries: StateFlow<List<DashboardEntry>>
    suspend fun upsert(owner: PluginId, spec: WidgetSpec)
    suspend fun remove(owner: PluginId, widgetId: String)
    suspend fun removeAll(owner: PluginId)
    suspend fun move(owner: PluginId, widgetId: String, toPosition: Int)

    /**
     * Marks the default widget [widgetId] of [owner] as seeded; true only the first time, so each default (also one a
     * later version adds) is added once and a widget the user removed does not come back.
     */
    suspend fun markSeeded(owner: PluginId, widgetId: String): Boolean
}

/** Port: which plugins the user has enabled (config, realm-independent). */
interface PluginEnablementStore {
    val enabled: StateFlow<Map<PluginId, Boolean>>
    suspend fun set(id: PluginId, enabled: Boolean)
}

class InMemorySettingsStore : SettingsStore {
    private val state = MutableStateFlow<Map<PluginId, Map<String, JsonPrimitive>>>(emptyMap())
    override fun observe(owner: PluginId): Flow<Map<String, JsonPrimitive>> = state.map { it[owner].orEmpty() }
    override suspend fun set(owner: PluginId, key: String, value: JsonPrimitive?) = state.update { all ->
        val current = all[owner].orEmpty()
        all + (owner to if (value == null) current - key else current + (key to value))
    }
}

class InMemoryKeyValueStores : KeyValueStoreFactory {
    private val data = mutableMapOf<PluginId, MutableMap<String, JsonElement>>()
    override fun forPlugin(owner: PluginId): KeyValueStore = object : KeyValueStore {
        override suspend fun get(key: String): JsonElement? = synchronized(data) { data[owner]?.get(key) }
        override suspend fun set(key: String, value: JsonElement?) {
            synchronized(data) {
                val map = data.getOrPut(owner) { mutableMapOf() }
                if (value == null) map.remove(key) else map[key] = value
            }
        }
    }
}

class InMemoryDashboardStore : DashboardStore {
    private val state = MutableStateFlow<List<DashboardEntry>>(emptyList())
    private val seeded = mutableSetOf<Pair<PluginId, String>>()
    override val entries: StateFlow<List<DashboardEntry>> = state
    override suspend fun markSeeded(owner: PluginId, widgetId: String): Boolean = synchronized(seeded) { seeded.add(owner to widgetId) }
    override suspend fun upsert(owner: PluginId, spec: WidgetSpec) = state.update { list ->
        val index = list.indexOfFirst { it.owner == owner && it.spec.id == spec.id }
        if (index >= 0) list.toMutableList().also { it[index] = it[index].copy(spec = spec) }
        else list + DashboardEntry(owner, spec, list.size)
    }
    override suspend fun remove(owner: PluginId, widgetId: String) = state.update { list -> reindex(list.filterNot { it.owner == owner && it.spec.id == widgetId }) }
    override suspend fun removeAll(owner: PluginId) = state.update { list -> reindex(list.filterNot { it.owner == owner }) }
    override suspend fun move(owner: PluginId, widgetId: String, toPosition: Int) = state.update { list ->
        val entry = list.firstOrNull { it.owner == owner && it.spec.id == widgetId } ?: return@update list
        val rest = list - entry
        reindex(rest.toMutableList().also { it.add(toPosition.coerceIn(0, rest.size), entry) })
    }
    private fun reindex(list: List<DashboardEntry>) = list.mapIndexed { i, e -> e.copy(position = i) }
}

class InMemoryPluginEnablementStore(defaults: Map<PluginId, Boolean> = emptyMap()) : PluginEnablementStore {
    private val state = MutableStateFlow(defaults)
    override val enabled: StateFlow<Map<PluginId, Boolean>> = state
    override suspend fun set(id: PluginId, enabled: Boolean) = state.update { it + (id to enabled) }
}
