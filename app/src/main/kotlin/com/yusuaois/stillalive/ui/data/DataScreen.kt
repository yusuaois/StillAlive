package com.yusuaois.stillalive.ui.data

import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.PrivacyClass
import com.yusuaois.stillalive.core.model.data.Resolution
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.data.StreamDescriptor
import com.yusuaois.stillalive.core.model.json.ModelJson
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeSession
import com.yusuaois.stillalive.core.ui.format.ValueFormat
import com.yusuaois.stillalive.ui.common.DemoDataBanner
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

data class MetricRow(val descriptor: MetricDescriptor, val today: String, val queryJson: String)
data class StateRow(val descriptor: StateDescriptor, val current: String?)
/** The session's catalog; [demo] is set when the values come from a replay and labels them with the scenario name. */
data class CatalogContent(
    val metrics: List<MetricRow>,
    val states: List<StateRow>,
    val events: List<EventDescriptor>,
    val streams: List<StreamDescriptor>,
    val demo: LocalizedText? = null,
)

/** Data page: the live catalog of the current session, also the reference for scripts. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DataViewModel @Inject constructor(controller: RuntimeController, private val wallTime: WallTimeSource) : ViewModel() {

    val content: StateFlow<CatalogContent?> = controller.session.flatMapLatest { s ->
        if (s == null) flowOf(null) else combine(s.catalog.version, refresh()) { _, _ -> }.mapLatest { build(s) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun refresh() = flow {
        while (true) {
            emit(Unit)
            wallTime.sleep(3.seconds)
        }
    }

    private suspend fun build(s: RuntimeSession): CatalogContent {
        val metrics = s.catalog.metrics.sortedBy { it.id.value }.map { d ->
            val query = MetricQuery(d.id, TimeRange.Today, agg = d.defaultAggregation)
            val value = runCatching { s.hub.query(query).value }.getOrNull()
            MetricRow(d, ValueFormat.format(value, d.unit, s.clock.zone), ModelJson.encodeToString(MetricQuery.serializer(), query))
        }
        val states = s.catalog.states.sortedBy { it.id.value }.map { d -> StateRow(d, s.hub.state(d.id).value.value) }
        val demo = if (s.realm == Realm.REPLAY) s.replay?.scenario?.name ?: RuntimeSession.DEMO_DATA else null
        return CatalogContent(metrics, states, s.catalog.events.sortedBy { it.type.value }, s.catalog.streams.sortedBy { it.id }, demo)
    }
}

private enum class Section(val label: Int) { METRICS(R.string.data_metrics), STATES(R.string.data_states), EVENTS(R.string.data_events), STREAMS(R.string.data_streams) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DataScreen(viewModel: DataViewModel = hiltViewModel()) {
    val content by viewModel.content.collectAsStateWithLifecycle()
    var section by rememberSaveable { mutableStateOf(Section.METRICS) }
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val copied = stringResource(R.string.data_copied)
    val language = LocalConfiguration.current.locales[0].toLanguageTag()

    Box(Modifier.fillMaxSize()) {
        val c = content
        if (c == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
            return@Box
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize().testTag("dataCatalog")) {
            c.demo?.let { demo ->
                item(key = "demo") { DemoDataBanner(demo.resolve(language)) }
            }
            item(key = "sections") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Section.entries.forEach { s ->
                        val count = when (s) {
                            Section.METRICS -> c.metrics.size
                            Section.STATES -> c.states.size
                            Section.EVENTS -> c.events.size
                            Section.STREAMS -> c.streams.size
                        }
                        FilterChip(selected = section == s, onClick = { section = s }, label = { Text("${stringResource(s.label)} ($count)") }, modifier = Modifier.testTag("dataSection_${s.name}"))
                    }
                }
            }
            when (section) {
                Section.METRICS -> items(c.metrics, key = { it.descriptor.id.value }) { row ->
                    MetricCard(row, language) { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("query", row.queryJson))); snackbar.showSnackbar(copied) } }
                }
                Section.STATES -> items(c.states, key = { it.descriptor.id.value }) { StateCard(it, language) }
                Section.EVENTS -> items(c.events, key = { it.type.value }) { EventCard(it, language) }
                Section.STREAMS -> items(c.streams, key = { it.id }) { StreamCard(it, language) }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun CatalogCard(title: String, id: String, value: String?, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth().testTag("catalog_$id")) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (value != null) Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("value_$id"))
            }
            Text(id, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}

@Composable
private fun Detail(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun MetricCard(row: MetricRow, language: String, onCopy: () -> Unit) {
    val d = row.descriptor
    CatalogCard(d.displayName.resolve(language), d.id.value, row.today) {
        Detail(d.description.resolve(language))
        Detail(stringResource(R.string.data_unit, d.unit, d.valueType.name.lowercase()))
        val aggregations = d.aggregations.sortedBy { it.ordinal }.joinToString(", ") { a -> a.name.lowercase() + if (a == d.defaultAggregation) " *" else "" }
        Detail(stringResource(R.string.data_aggregations, aggregations))
        Detail(stringResource(R.string.data_resolution, resolution(d.resolution), d.owner.value))
        TextButton(onClick = onCopy, modifier = Modifier.testTag("copy_${d.id.value}"), contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.data_copy_query)) }
    }
}

@Composable
private fun StateCard(row: StateRow, language: String) {
    val d = row.descriptor
    val current = row.current?.let { v -> d.values.firstOrNull { it.id == v }?.label?.resolve(language) ?: v } ?: "–"
    CatalogCard(d.displayName.resolve(language), d.id.value, current) {
        Detail(d.description.resolve(language))
        Detail(stringResource(R.string.data_values, d.values.joinToString(", ") { "${it.id} (${it.label.resolve(language)})" }))
        Detail(stringResource(R.string.data_owner, d.owner.value))
    }
}

@Composable
private fun EventCard(d: EventDescriptor, language: String) {
    CatalogCard(d.displayName.resolve(language), d.type.value, null) {
        Detail(d.description.resolve(language))
        Detail(stringResource(R.string.data_fields, d.fields.joinToString(", ") { f -> f.name + " (" + listOfNotNull(f.type.name.lowercase(), f.unit, if (f.required) null else "optional").joinToString(", ") + ")" }))
        Detail(stringResource(R.string.data_owner, d.owner.value))
    }
}

@Composable
private fun StreamCard(d: StreamDescriptor, language: String) {
    CatalogCard(d.displayName.resolve(language), d.id, null) {
        Detail(d.description.resolve(language))
        Detail(stringResource(R.string.data_stream, d.payload, d.unit ?: "–", d.rate))
        Detail(stringResource(if (d.privacy == PrivacyClass.RAW) R.string.data_privacy_raw else R.string.data_privacy_other, d.privacy.name.lowercase()))
    }
}

@Composable
private fun resolution(r: Resolution): String = when (r) {
    Resolution.Exact -> stringResource(R.string.data_resolution_exact)
    Resolution.PerEvent -> stringResource(R.string.data_resolution_event)
    is Resolution.Sampled -> stringResource(R.string.data_resolution_sampled, ValueFormat.duration(r.periodMs, LocalConfiguration.current.locales[0]))
}
