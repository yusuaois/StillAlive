package com.yusuaois.stillalive.core.datahub

import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.data.StreamDescriptor
import com.yusuaois.stillalive.core.model.id.DataIds
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.pluginapi.DataCatalogView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The single catalog of all data items. Owners register what their manifest declares; every ID must lie in the
 * owner's namespace and may be registered by one owner only.
 */
class DataCatalog : DataCatalogView {
    private val lock = Any()
    private val metricMap = LinkedHashMap<MetricId, MetricDescriptor>()
    private val stateMap = LinkedHashMap<StateId, StateDescriptor>()
    private val eventMap = LinkedHashMap<EventType, EventDescriptor>()
    private val streamMap = LinkedHashMap<String, StreamDescriptor>()
    private val mutableVersion = MutableStateFlow(0)

    val version: StateFlow<Int> = mutableVersion.asStateFlow()

    fun register(
        owner: PluginId,
        metrics: List<MetricDescriptor> = emptyList(),
        states: List<StateDescriptor> = emptyList(),
        events: List<EventDescriptor> = emptyList(),
        streams: List<StreamDescriptor> = emptyList(),
    ) {
        synchronized(lock) {
            metrics.forEach { check(owner, it.id.value, it.owner); claim(metricMap, it.id, it, owner) { d -> d.owner } }
            states.forEach { check(owner, it.id.value, it.owner); claim(stateMap, it.id, it, owner) { d -> d.owner } }
            events.forEach { check(owner, it.type.value, it.owner); claim(eventMap, it.type, it, owner) { d -> d.owner } }
            streams.forEach { check(owner, it.id, it.owner); claim(streamMap, it.id, it, owner) { d -> d.owner } }
        }
        mutableVersion.update { it + 1 }
    }

    fun unregister(owner: PluginId) {
        synchronized(lock) {
            metricMap.values.removeAll { it.owner == owner }
            stateMap.values.removeAll { it.owner == owner }
            eventMap.values.removeAll { it.owner == owner }
            streamMap.values.removeAll { it.owner == owner }
        }
        mutableVersion.update { it + 1 }
    }

    private fun check(owner: PluginId, id: String, declaredOwner: PluginId) {
        require(declaredOwner == owner) { "$id is declared for ${declaredOwner.value}, registered by ${owner.value}" }
        require(DataIds.belongsTo(id, owner.value)) { "$id is outside the namespace of ${owner.value}" }
    }

    private fun <K, V> claim(map: MutableMap<K, V>, key: K, value: V, owner: PluginId, ownerOf: (V) -> PluginId) {
        val existing = map[key]
        require(existing == null || ownerOf(existing) == owner) { "$key is already registered by ${existing?.let(ownerOf)}" }
        map[key] = value
    }

    override val metrics: List<MetricDescriptor> get() = synchronized(lock) { metricMap.values.toList() }
    override val states: List<StateDescriptor> get() = synchronized(lock) { stateMap.values.toList() }
    override val events: List<EventDescriptor> get() = synchronized(lock) { eventMap.values.toList() }
    override val streams: List<StreamDescriptor> get() = synchronized(lock) { streamMap.values.toList() }
    override fun metric(id: MetricId): MetricDescriptor? = synchronized(lock) { metricMap[id] }
    override fun state(id: StateId): StateDescriptor? = synchronized(lock) { stateMap[id] }
    override fun event(type: EventType): EventDescriptor? = synchronized(lock) { eventMap[type] }
}
