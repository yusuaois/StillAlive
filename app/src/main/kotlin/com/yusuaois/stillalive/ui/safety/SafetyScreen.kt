package com.yusuaois.stillalive.ui.safety

import com.yusuaois.stillalive.core.ui.layout.EqualWidthRows
import android.app.Activity
import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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
import com.yusuaois.stillalive.core.datahub.query.InvalidQueryException
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.permissions.CapabilityRequest
import com.yusuaois.stillalive.core.permissions.PermissionManager
import com.yusuaois.stillalive.core.permissions.SettingsScreen
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.pluginapi.SettingField
import com.yusuaois.stillalive.core.pluginapi.SettingsValues
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeEnvironment
import com.yusuaois.stillalive.core.runtime.RuntimeSession
import com.yusuaois.stillalive.core.ui.format.DateFormats
import com.yusuaois.stillalive.di.ApplicationScope
import com.yusuaois.stillalive.feature.safety.Routine
import com.yusuaois.stillalive.feature.safety.SafetyConfig
import com.yusuaois.stillalive.feature.safety.SafetyDefaults
import com.yusuaois.stillalive.feature.safety.SafetyIds
import com.yusuaois.stillalive.feature.safety.SafetyManifest
import com.yusuaois.stillalive.feature.safety.SafetySettings
import com.yusuaois.stillalive.ui.settings.SettingRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZonedDateTime
import javax.inject.Inject
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

data class SafetyPageState(
    val config: SafetyConfig = SafetyConfig(),
    val values: Map<String, JsonPrimitive> = emptyMap(),
    val status: String? = null,
    val lastSignal: ZonedDateTime? = null,
    val thresholdMinutes: Long? = null,
    val weekdays: String = "—",
    val weekends: String = "—",
    val learnedDays: Int = 0,
    val sms: CapabilityStatus? = null,
    val fullScreen: CapabilityStatus? = null,
)

/** The safety check's page: explanation, status, learned routine, pause, contact and settings. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SafetyViewModel @Inject constructor(
    private val env: RuntimeEnvironment,
    private val controller: RuntimeController,
    private val permissions: PermissionManager,
    private val wallTime: WallTimeSource,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val ticks: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            wallTime.sleep(2.seconds)
        }
    }

    val state: StateFlow<SafetyPageState> =
        combine(env.settingsStore.observe(SafetyManifest.ID), controller.session, permissions.status, ticks) { values, session, caps, _ -> Triple(values, session, caps) }
            .mapLatest { (values, session, caps) ->
                val config = SafetySettings.config(SettingsValues(SafetySettings.schema, values))
                val base = SafetyPageState(config, values, sms = caps[Capability.SEND_ALERTS], fullScreen = caps[Capability.FULL_SCREEN_ALERTS])
                if (session == null) return@mapLatest base
                // right after a session switch the plugins may not have registered their metrics yet
                try {
                    withSession(base, session)
                } catch (e: InvalidQueryException) {
                    base
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SafetyPageState())

    private suspend fun withSession(base: SafetyPageState, session: RuntimeSession): SafetyPageState {
        val config = base.config
        val zone = session.clock.zone
        val now = session.clock.now()
        val last = session.hub.query(MetricQuery(SafetyIds.LAST_SIGNAL_AT, TimeRange.Last(30.days), agg = Aggregation.LAST)).value
        val signals = session.hub.events(EventFilter(SafetyIds.SIGNAL_EVENT.value), TimeRange.Last(SafetyDefaults.LEARNING_WINDOW + 1.days), 50_000).map { it.at }
        val routine = Routine.learn(signals, now, zone, config.activeStart, config.activeEnd)
        fun hours(group: Int) = routine.activeHours(group)?.let { (a, b) -> "$a–$b" } ?: "—"
        return base.copy(
            status = session.hub.state(SafetyIds.STATUS).value.value,
            lastSignal = last?.let { Instant.ofEpochMilli(it.toLong()).atZone(zone) },
            thresholdMinutes = session.hub.query(MetricQuery(SafetyIds.THRESHOLD, TimeRange.Last(1.days), agg = Aggregation.LAST)).value?.toLong()?.div(60_000),
            weekdays = hours(0),
            weekends = hours(1),
            learnedDays = routine.days.sum(),
        )
    }

    fun set(field: SettingField, value: JsonPrimitive) {
        val valid = field.validate(value) ?: return
        appScope.launch { env.settingsStore.set(SafetyManifest.ID, field.key, if (valid == field.defaultValue) null else valid) }
    }

    fun reset(field: SettingField) {
        appScope.launch { env.settingsStore.set(SafetyManifest.ID, field.key, null) }
    }

    fun request(capability: Capability): CapabilityRequest = permissions.request(capability)
    fun onRequesting(permission: String, activity: Activity) = permissions.onRequesting(permission, activity)
    fun onResult(permission: String, granted: Boolean, activity: Activity) = permissions.onPermissionResult(permission, granted, activity)
    fun settings(screen: SettingsScreen): Intent = permissions.settingsIntent(screen)

    fun setEnabled(on: Boolean) = set(SafetySettings.schema.field(SafetySettings.ENABLED)!!, JsonPrimitive(on))

    fun pause(reason: String) = invoke(
        SafetyIds.ACTION_PAUSE,
        buildJsonObject {
            put("reason", reason)
            if (reason == "SLEEP") put("until", SafetyDefaults.SLEEP_UNTIL) else put("minutes", SafetyDefaults.AWAY_PAUSE.inWholeMinutes)
        },
    )

    fun resume() = invoke(SafetyIds.ACTION_RESUME, buildJsonObject { })

    private fun invoke(name: String, args: kotlinx.serialization.json.JsonObject) {
        appScope.launch { controller.session.value?.host?.invokeAction(SafetyManifest.ID, PluginAction(name, args, ActionOrigin.WIDGET)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SafetyScreen(viewModel: SafetyViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    val language = locale.toLanguageTag()
    val c = state.config
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("safety_page"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
            Text(stringResource(R.string.safety_disclaimer), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(16.dp))
        }
        Text(stringResource(R.string.safety_intro), style = MaterialTheme.typography.bodyMedium)
        Section(stringResource(R.string.safety_how_title)) {
            Text(stringResource(R.string.safety_how_1, c.minThreshold.inWholeMinutes), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.safety_how_2, c.toFullScreen.inWholeMinutes), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.safety_how_3, c.toContact.inWholeMinutes), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.safety_signs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.safety_not_watched), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Section(stringResource(R.string.safety_routine_title)) {
            Text(stringResource(R.string.safety_routine, state.weekdays, state.weekends, state.learnedDays), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.safety_last_sign, state.lastSignal?.format(DateFormats.weekdayTime(locale)) ?: "—"), style = MaterialTheme.typography.bodyMedium)
            state.thresholdMinutes?.let { Text(stringResource(R.string.safety_threshold_now, it), style = MaterialTheme.typography.bodyMedium) }
        }
        Text(stringResource(R.string.safety_status, statusText(state.status)), style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("safety_status"))
        if (c.enabled) {
            EqualWidthRows(maxPerRow = 3) {
                OutlinedButton(onClick = { viewModel.pause("AWAY") }, modifier = Modifier.testTag("safety_pause_away")) {
                    Text(stringResource(R.string.safety_pause_away, SafetyDefaults.AWAY_PAUSE.inWholeHours))
                }
                OutlinedButton(onClick = { viewModel.pause("SLEEP") }, modifier = Modifier.testTag("safety_pause_sleep")) {
                    Text(stringResource(R.string.safety_pause_sleep, SafetyDefaults.SLEEP_UNTIL))
                }
                OutlinedButton(onClick = viewModel::resume, modifier = Modifier.testTag("safety_resume")) { Text(stringResource(R.string.safety_resume)) }
            }
            OutlinedButton(onClick = { viewModel.setEnabled(false) }, modifier = Modifier.fillMaxWidth().testTag("safety_turn_off")) { Text(stringResource(R.string.safety_turn_off)) }
        } else {
            Button(onClick = { viewModel.setEnabled(true) }, modifier = Modifier.fillMaxWidth().testTag("safety_turn_on")) { Text(stringResource(R.string.safety_turn_on)) }
        }
        Permissions(state, viewModel)
        HorizontalDivider()
        Text(stringResource(R.string.safety_settings_title), style = MaterialTheme.typography.titleLarge)
        SafetySettings.schema.fields.filter { it.key != SafetySettings.ENABLED }.forEach { field ->
            val stored = state.values[field.key]
            SettingRow(
                owner = SafetyManifest.ID, field = field, value = stored ?: field.defaultValue, isDefault = stored == null, language = language,
                onSet = { viewModel.set(field, it) }, onReset = { viewModel.reset(field) },
            )
        }
    }
}

@Composable
private fun statusText(status: String?): String = SafetyManifest.manifest.states.first().values.firstOrNull { it.id == status }
    ?.label?.resolve(LocalConfiguration.current.locales[0].toLanguageTag()) ?: stringResource(R.string.safety_status_unknown)

/**
 * What the check needs from the phone: the SMS permission (asked here), Android's full-screen permission, and vendor
 * settings no API can read (banners, "show on lock screen", SMS confirmations), with links to check them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Permissions(state: SafetyPageState, viewModel: SafetyViewModel) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    var pending by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val permission = pending
        if (permission != null && activity != null) viewModel.onResult(permission, granted, activity)
        pending = null
    }
    @Composable
    fun Ask(capability: Capability, status: CapabilityStatus?, tag: String) {
        val request = remember(status) { viewModel.request(capability) }
        when (request) {
            is CapabilityRequest.Runtime -> Button(
                onClick = {
                    if (activity != null) {
                        pending = request.permission
                        viewModel.onRequesting(request.permission, activity)
                        launcher.launch(request.permission)
                    }
                },
                modifier = Modifier.testTag(tag),
            ) { Text(stringResource(R.string.permission_allow)) }
            is CapabilityRequest.Settings -> OutlinedButton(onClick = { context.startActivity(viewModel.settings(request.screen)) }, modifier = Modifier.testTag(tag)) {
                Text(stringResource(R.string.permission_open_settings))
            }
            CapabilityRequest.None, CapabilityRequest.Unavailable -> Unit
        }
    }
    Section(stringResource(R.string.safety_permissions_title)) {
        Text(stringResource(R.string.safety_permission_sms, capabilityText(state.sms)), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("safety_sms_status"))
        Ask(Capability.SEND_ALERTS, state.sms, "safety_sms_allow")
        Text(stringResource(R.string.safety_permission_full_screen, capabilityText(state.fullScreen)), style = MaterialTheme.typography.bodyMedium)
        Ask(Capability.FULL_SCREEN_ALERTS, state.fullScreen, "safety_full_screen_allow")
        Text(stringResource(R.string.safety_vendor_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { context.startActivity(viewModel.settings(SettingsScreen.APP_NOTIFICATIONS)) }, modifier = Modifier.testTag("safety_notification_settings")) {
                Text(stringResource(R.string.safety_open_notification_settings))
            }
            TextButton(onClick = { context.startActivity(viewModel.settings(SettingsScreen.APP_DETAILS)) }, modifier = Modifier.testTag("safety_app_details")) {
                Text(stringResource(R.string.safety_open_app_details))
            }
        }
    }
}

@Composable
private fun capabilityText(status: CapabilityStatus?): String = stringResource(
    when (status) {
        CapabilityStatus.GRANTED, CapabilityStatus.NOT_APPLICABLE -> R.string.safety_permission_yes
        null -> R.string.safety_status_unknown
        else -> R.string.safety_permission_no
    },
)

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
