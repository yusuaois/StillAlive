package com.yusuaois.stillalive.ui.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.permissions.PermissionManager
import com.yusuaois.stillalive.core.pluginhost.PluginState
import com.yusuaois.stillalive.core.pluginhost.PluginStatus
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeSession
import com.yusuaois.stillalive.core.ui.format.ValueFormat
import com.yusuaois.stillalive.di.ApplicationScope
import com.yusuaois.stillalive.ui.onboarding.statusLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

data class MetricLine(val id: String, val name: LocalizedText, val value: String)

data class PluginCard(
    val status: PluginStatus,
    val capabilities: List<Triple<Capability, Boolean, CapabilityStatus?>>,
    val metrics: List<MetricLine>,
    val widgets: List<LocalizedText>,
)

/** Plugins page: state, capabilities, metrics with today's values, default widgets, enable switch. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PluginsViewModel @Inject constructor(
    private val controller: RuntimeController,
    permissions: PermissionManager,
    private val wallTime: WallTimeSource,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val ticks: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            wallTime.sleep(2.seconds)
        }
    }

    val cards: StateFlow<List<PluginCard>> = controller.session.flatMapLatest { session ->
        if (session == null) flowOf(emptyList())
        else combine(session.host.plugins, permissions.status, ticks) { statuses, caps, _ -> statuses to caps }
            .mapLatest { (statuses, caps) -> statuses.sortedBy { it.manifest.id.value }.map { card(session, it, caps) } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setEnabled(id: PluginId, enabled: Boolean) {
        appScope.launch { controller.session.value?.host?.setEnabled(id, enabled) }
    }

    fun restart(id: PluginId) {
        appScope.launch { controller.session.value?.host?.restart(id) }
    }

    private suspend fun card(session: RuntimeSession, status: PluginStatus, caps: Map<Capability, CapabilityStatus>): PluginCard {
        val m = status.manifest
        val capabilities = m.requiredCapabilities.map { Triple(it, true, caps[it]) } + m.optionalCapabilities.map { Triple(it, false, caps[it]) }
        val metrics = m.metrics.map { descriptor ->
            val value = runCatching { session.hub.query(MetricQuery(descriptor.id, TimeRange.Today)).value }.getOrNull()
            MetricLine(descriptor.id.value, descriptor.displayName, ValueFormat.format(value, descriptor.unit, session.clock.zone))
        }
        return PluginCard(status, capabilities, metrics, m.defaultWidgets.map { it.title })
    }
}

@Composable
fun PluginsScreen(viewModel: PluginsViewModel = hiltViewModel()) {
    val cards by viewModel.cards.collectAsStateWithLifecycle()
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(R.string.plugins_discovered, cards.size), style = MaterialTheme.typography.titleMedium)
        cards.forEach { card -> PluginCardView(card, language, viewModel) }
    }
}

@Composable
private fun PluginCardView(card: PluginCard, language: String, viewModel: PluginsViewModel) {
    val m = card.status.manifest
    val id = m.id.value
    Card(modifier = Modifier.fillMaxWidth().testTag("plugin_$id")) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(m.displayName.resolve(language), style = MaterialTheme.typography.titleMedium)
                    Text("$id ${m.version}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = card.status.state != PluginState.DISABLED,
                    onCheckedChange = { viewModel.setEnabled(m.id, it) },
                    modifier = Modifier.testTag("pluginEnabled_$id"),
                )
            }
            Text(stringResource(pluginStateLabel(card.status.state)), style = MaterialTheme.typography.labelLarge, modifier = Modifier.testTag("pluginState_$id"))
            card.status.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (card.status.state == PluginState.FAILED) {
                OutlinedButton(onClick = { viewModel.restart(m.id) }) { Text(stringResource(R.string.plugins_restart)) }
            }
            Text(m.description.resolve(language), style = MaterialTheme.typography.bodyMedium)

            Text(stringResource(R.string.plugins_capabilities), style = MaterialTheme.typography.labelLarge)
            if (card.capabilities.isEmpty()) Text(stringResource(R.string.plugins_none), style = MaterialTheme.typography.bodySmall)
            card.capabilities.forEach { (capability, required, status) ->
                val kind = stringResource(if (required) R.string.plugins_required else R.string.plugins_optional)
                val state = status?.let { stringResource(statusLabel(it)) } ?: "–"
                Text("${stringResource(capabilityLabel(capability))} ($kind): $state", style = MaterialTheme.typography.bodySmall)
            }

            Text(stringResource(R.string.plugins_metrics), style = MaterialTheme.typography.labelLarge)
            card.metrics.forEach { metric ->
                Row(modifier = Modifier.testTag("metric_${metric.id}")) {
                    Text(metric.name.resolve(language), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Text(metric.value, style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(stringResource(R.string.plugins_widgets), style = MaterialTheme.typography.labelLarge)
            Text(card.widgets.joinToString(" · ") { it.resolve(language) }.ifEmpty { stringResource(R.string.plugins_none) }, style = MaterialTheme.typography.bodySmall)
        }
    }
}

fun pluginStateLabel(state: PluginState): Int = when (state) {
    PluginState.DISABLED -> R.string.plugin_state_disabled
    PluginState.NEEDS_PERMISSION -> R.string.plugin_state_needs_permission
    PluginState.STARTING -> R.string.plugin_state_starting
    PluginState.RUNNING -> R.string.plugin_state_running
    PluginState.DEGRADED -> R.string.plugin_state_degraded
    PluginState.FAILED -> R.string.plugin_state_failed
    PluginState.STOPPED -> R.string.plugin_state_stopped
}

private fun capabilityLabel(capability: Capability): Int = when (capability) {
    Capability.NOTIFICATIONS -> R.string.capability_notifications
    Capability.ACTIVITY_RECOGNITION -> R.string.capability_activity_recognition
    Capability.BACKGROUND_SENSING -> R.string.capability_background_sensing
    Capability.IGNORE_BATTERY_OPTIMIZATIONS -> R.string.capability_battery
    Capability.HEALTH_CONNECT_HYDRATION -> R.string.capability_health_connect
    Capability.SEND_ALERTS -> R.string.capability_send_alerts
    Capability.NETWORK -> R.string.capability_network
    Capability.FULL_SCREEN_ALERTS -> R.string.capability_full_screen
}
