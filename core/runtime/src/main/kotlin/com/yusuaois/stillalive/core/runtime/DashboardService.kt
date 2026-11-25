package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.pluginhost.DashboardEntry
import com.yusuaois.stillalive.core.pluginhost.DashboardStore
import com.yusuaois.stillalive.core.pluginhost.PluginState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A widget on the dashboard together with its owner's state (a failed plugin renders a "plugin failed" card). */
data class DashboardItem(val entry: DashboardEntry, val ownerState: PluginState?) {
    val ownerAvailable: Boolean
        get() = entry.owner == PluginId.CORE || entry.owner == DashboardService.USER ||
            ownerState == PluginState.RUNNING || ownerState == PluginState.DEGRADED
}

/**
 * The dashboard of the current session: layout from the realm-independent [DashboardStore], owner states from the
 * session's plugin host. The core widgets belong to the system pseudo-plugin `core`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DashboardService(private val store: DashboardStore, controller: RuntimeController, scope: CoroutineScope) {

    val items: StateFlow<List<DashboardItem>> = combine(
        store.entries,
        controller.session.flatMapLatest { s -> s?.host?.plugins ?: flowOf(emptyList()) }
            .map { list -> list.associate { it.manifest.id to it.state } },
    ) { entries, states -> entries.sortedBy { it.position }.map { DashboardItem(it, states[it.owner]) } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /**
     * Adds each core widget once (also one a newer version brings) and updates one still on the dashboard when its
     * definition changed, e.g. new title translations. A removed core widget stays removed.
     */
    suspend fun ensureCoreWidgets() {
        CORE_WIDGETS.forEach { spec ->
            when {
                store.markSeeded(PluginId.CORE, spec.id) -> store.upsert(PluginId.CORE, spec)
                store.entries.value.any { it.owner == PluginId.CORE && it.spec.id == spec.id && it.spec != spec } -> store.upsert(PluginId.CORE, spec)
            }
        }
    }

    suspend fun remove(owner: PluginId, widgetId: String) = store.remove(owner, widgetId)
    suspend fun move(owner: PluginId, widgetId: String, toPosition: Int) = store.move(owner, widgetId, toPosition)

    /** Adds a widget the user built in the wizard (owner [USER], appended at the end). */
    suspend fun addUserWidget(spec: WidgetSpec) = store.upsert(USER, spec)

    /** `user-<n>` with n one above the highest number in use. */
    fun nextUserWidgetId(): String {
        val used = store.entries.value.filter { it.owner == USER }.mapNotNull { it.spec.id.removePrefix(USER_PREFIX).toIntOrNull() }
        return USER_PREFIX + ((used.maxOrNull() ?: 0) + 1)
    }

    companion object {
        val USER = PluginId("user")
        private const val USER_PREFIX = "user-"

        val CORE_WIDGETS = listOf(
            WidgetSpec(
                id = "current-posture", preset = "status", title = LocalizedText.of("Current activity", "Aktuelle Aktivität", "当前活动"),
                bindings = buildJsonObject { putJsonObject("value") { put("state", CoreIds.POSTURE.value) } }, span = 2,
            ),
            WidgetSpec(
                id = "today-timeline", preset = "timeline", title = LocalizedText.of("Today", "Heute", "今天"),
                bindings = buildJsonObject {
                    putJsonObject("value") {
                        put("state", CoreIds.POSTURE.value)
                        put("range", "today")
                    }
                },
                span = 2,
            ),
        )
    }
}
