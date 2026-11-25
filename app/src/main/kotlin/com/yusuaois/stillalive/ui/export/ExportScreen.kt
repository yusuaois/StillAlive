package com.yusuaois.stillalive.ui.export

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.datahub.query.InvalidQueryException
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.SettingField
import com.yusuaois.stillalive.core.pluginapi.SettingsValues
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeEnvironment
import com.yusuaois.stillalive.di.ApplicationScope
import com.yusuaois.stillalive.feature.export.ExportConfig
import com.yusuaois.stillalive.feature.export.ExportDefaults
import com.yusuaois.stillalive.feature.export.ExportIds
import com.yusuaois.stillalive.feature.export.ExportManifest
import com.yusuaois.stillalive.feature.export.ExportMessages
import com.yusuaois.stillalive.feature.export.ExportSettings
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
import java.time.Instant
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import java.util.Locale

/** What the export page shows. */
data class ExportPageState(
    val config: ExportConfig = ExportConfig(),
    val values: Map<String, JsonPrimitive> = emptyMap(),
    val replay: Boolean = false,
    val status: String? = null,
    val backlog: Int = 0,
    /** Display name, telemetry key and the owning plugin's condition (if any) of every metric that is sent. */
    val sent: List<Triple<LocalizedText, String, LocalizedText?>> = emptyList(),
    val previewRange: String = "",
    val preview: String = "",
)

/**
 * The export page: what is sent, where to and how often, a preview of the next message, the settings and the switch.
 * The preview uses the exporter's own message code on the session's `ExportReader`, so it shows exactly what is sent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ExportViewModel @Inject constructor(
    private val env: RuntimeEnvironment,
    private val controller: RuntimeController,
    private val wallTime: WallTimeSource,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val ticks: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            wallTime.sleep(2.seconds)
        }
    }

    val state: StateFlow<ExportPageState> = combine(env.settingsStore.observe(ExportManifest.ID), controller.session, ticks) { values, session, _ -> values to session }
        .mapLatest { (values, session) ->
            val config = ExportSettings.config(SettingsValues(ExportSettings.schema, values))
            if (session == null) return@mapLatest ExportPageState(config, values)
            val reader = session.host.exportReader()
            val catalog = session.hub.catalog()
            val now = session.clock.now()
            val size = config.bucket.inWholeMilliseconds
            // the bucket in progress so far; right after a bucket boundary the one that just closed
            var from = now - Math.floorMod(now, size)
            var to = now - Math.floorMod(now, MINUTE)
            if (to - from < MINUTE) {
                from -= size
                to = from + size
            }
            val bucket = ExportMessages.read(reader, from, to, session.clock.zone)
            val time = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).withZone(session.clock.zone)
            ExportPageState(
                config = config,
                values = values,
                replay = session.realm == Realm.REPLAY,
                status = session.hub.state(ExportIds.STATUS).value.value,
                // the export plugin of a session that just started may not have registered the backlog metric yet
                backlog = try {
                    session.hub.query(MetricQuery(ExportIds.BACKLOG, TimeRange.Last(ExportDefaults.MAX_BACKLOG), agg = Aggregation.LAST)).value?.toInt() ?: 0
                } catch (e: InvalidQueryException) {
                    0
                },
                sent = reader.metrics().map { Triple(catalog.metric(it.id)?.displayName ?: LocalizedText.verbatim(it.key), it.key, it.condition) },
                previewRange = "${time.format(Instant.ofEpochMilli(from))}–${time.format(Instant.ofEpochMilli(to))}",
                preview = ExportMessages.telemetryJson(listOf(bucket), pretty = true),
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ExportPageState())

    fun set(field: SettingField, value: JsonPrimitive) {
        val valid = field.validate(value) ?: return
        appScope.launch { env.settingsStore.set(ExportManifest.ID, field.key, if (valid == field.defaultValue) null else valid) }
    }

    fun reset(field: SettingField) {
        appScope.launch { env.settingsStore.set(ExportManifest.ID, field.key, null) }
    }

    fun setEnabled(on: Boolean) = set(ExportSettings.schema.field(ExportSettings.ENABLED)!!, JsonPrimitive(on))

    private companion object {
        const val MINUTE = 60_000L
    }
}

@Composable
fun ExportScreen(viewModel: ExportViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    val c = state.config
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("export_page"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.export_intro), style = MaterialTheme.typography.bodyMedium)

        Section(stringResource(R.string.export_what_title)) {
            state.sent.forEach { (name, key, condition) ->
                val suffix = condition?.let { " — ${it.resolve(language)}" }.orEmpty()
                Text("• ${name.resolve(language)} ($key)$suffix", style = MaterialTheme.typography.bodyMedium)
            }
            Text(stringResource(R.string.export_never), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Section(stringResource(R.string.export_where_title)) {
            Text(stringResource(R.string.export_where, c.host, c.port, c.department.ifBlank { "—" }), style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(if (state.replay) R.string.export_where_replay else R.string.export_where_live),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Section(stringResource(R.string.export_when_title)) {
            Text(stringResource(R.string.export_when, c.bucket.inWholeMinutes, ExportDefaults.MAX_BACKLOG.inWholeDays), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.export_network), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Section(stringResource(R.string.export_preview_title, state.previewRange)) {
            SelectionContainer {
                Text(state.preview, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("export_preview"))
            }
        }

        Text(stringResource(R.string.export_status, statusText(state.status), state.backlog), style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("export_status"))
        if (c.enabled) {
            OutlinedButton(onClick = { viewModel.setEnabled(false) }, modifier = Modifier.fillMaxWidth().testTag("export_turn_off")) { Text(stringResource(R.string.export_turn_off)) }
        } else {
            Button(onClick = { viewModel.setEnabled(true) }, modifier = Modifier.fillMaxWidth().testTag("export_turn_on")) { Text(stringResource(R.string.export_turn_on)) }
        }

        HorizontalDivider()
        Text(stringResource(R.string.export_settings_title), style = MaterialTheme.typography.titleLarge)
        ExportSettings.schema.fields.filter { it.key != ExportSettings.ENABLED }.forEach { field ->
            val stored = state.values[field.key]
            SettingRow(
                owner = ExportManifest.ID, field = field, value = stored ?: field.defaultValue, isDefault = stored == null, language = language,
                onSet = { viewModel.set(field, it) }, onReset = { viewModel.reset(field) },
            )
        }
    }
}

@Composable
private fun statusText(status: String?): String = stringResource(
    when (status) {
        "CONNECTED" -> R.string.export_status_connected
        "CONNECTING" -> R.string.export_status_connecting
        "NOT_SET_UP" -> R.string.export_status_not_set_up
        else -> R.string.export_status_off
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

