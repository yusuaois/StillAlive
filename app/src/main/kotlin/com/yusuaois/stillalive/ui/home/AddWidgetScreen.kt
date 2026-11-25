package com.yusuaois.stillalive.ui.home

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.Bucket
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.widget.DisplayUnits
import com.yusuaois.stillalive.core.model.widget.WidgetPresets
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.model.widget.WidgetValidation
import com.yusuaois.stillalive.core.runtime.DashboardService
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.ui.format.ValueFormat
import com.yusuaois.stillalive.core.ui.widget.WidgetBody
import com.yusuaois.stillalive.core.ui.widget.WidgetCard
import com.yusuaois.stillalive.core.ui.widget.WidgetResolver
import com.yusuaois.stillalive.core.ui.widget.WidgetState
import com.yusuaois.stillalive.di.ApplicationScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.toRoute
import com.yusuaois.stillalive.navigation.AddWidgetRoute
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject

/** What the user has picked so far; the spec is derived from it and validated like any other spec. */
data class WizardState(
    val preset: String = "kpi",
    val metric: MetricId? = null,
    val title: String = "",
    val range: String = "today",
    val agg: Aggregation? = null,
    val bucket: Bucket? = null,
    val unit: String? = null,
    val compareTo: String? = null,
    val better: String? = null,
    val goal: String = "",
    val span: Int = 1,
    val page: String = WidgetSpec.HOME,
    val trend: Boolean = false,
    val averageLine: Boolean = false,
)

/** Add-widget wizard: preset → metric from the catalog → options, with a live preview. */
@HiltViewModel
class AddWidgetViewModel @Inject constructor(
    private val dashboard: DashboardService,
    controller: RuntimeController,
    wallTime: WallTimeSource,
    @ApplicationScope private val appScope: CoroutineScope,
    savedState: SavedStateHandle,
) : ViewModel() {

    val session: DashboardSession? = controller.session.value?.let { DashboardSession(it, WidgetResolver(it.hub, it.clock, wallTime)) }
    private val widgetId = dashboard.nextUserWidgetId()
    private val mutableState = MutableStateFlow(WizardState(page = savedState.toRoute<AddWidgetRoute>().page))
    val state: StateFlow<WizardState> = mutableState.asStateFlow()

    private val catalog get() = session?.session?.catalog

    fun metrics(preset: String): List<MetricDescriptor> = catalog?.metrics.orEmpty().filter { compatible(preset, it) }.sortedBy { it.id.value }

    fun metric(id: MetricId?): MetricDescriptor? = id?.let { catalog?.metric(it) }

    fun update(transform: (WizardState) -> WizardState) = mutableState.update(transform)

    fun selectPreset(preset: String) = mutableState.update { s ->
        val keep = metric(s.metric)?.takeIf { compatible(preset, it) }
        val range = RANGES.getValue(preset).first()
        s.copy(
            preset = preset, metric = keep?.id, range = range, bucket = defaultBucket(preset, range),
            unit = keep?.let { defaultUnit(preset, it.unit) }, compareTo = null, better = null, goal = "", span = if (preset in CHARTS) 2 else 1,
        )
    }

    fun selectMetric(descriptor: MetricDescriptor, language: String) = mutableState.update { s ->
        s.copy(metric = descriptor.id, title = descriptor.displayName.resolve(language), agg = descriptor.defaultAggregation, unit = defaultUnit(s.preset, descriptor.unit))
    }

    fun selectRange(range: String) = mutableState.update { it.copy(range = range, bucket = defaultBucket(it.preset, range)) }

    /** The spec for the current choices, or null while no metric is chosen. */
    fun spec(s: WizardState): WidgetSpec? {
        val metric = metric(s.metric) ?: return null
        val chart = s.preset in CHARTS
        val query = buildJsonObject {
            put("metric", metric.id.value)
            put("range", s.range)
            s.agg?.let { put("agg", it.name.lowercase()) }
            if (chart) s.bucket?.let { put("bucket", it.label) }
        }
        val slot = when (s.preset) {
            "bar", "line" -> "series"
            "countdown" -> "target"
            else -> "value"
        }
        val options = buildJsonObject {
            s.unit?.let { put("unit", it) }
            if (s.preset == "kpi") s.compareTo?.let { put("compareTo", it) }
            if (s.preset == "kpi" || s.preset == "progress") s.better?.let { put("better", it) }
            if (s.preset == "progress") s.goal.replace(',', '.').toDoubleOrNull()?.let { put("goal", it) }
            if (chart && s.trend) put("movingAverage", TREND_BUCKETS)
            if (chart && s.averageLine) put("averageLine", true)
        }
        return WidgetSpec(
            id = widgetId, preset = s.preset, title = LocalizedText.verbatim(s.title.ifBlank { metric.displayName.english }),
            bindings = buildJsonObject { put(slot, query) }, options = options, span = s.span, page = s.page,
        )
    }

    fun validate(spec: WidgetSpec): WidgetValidation = WidgetPresets.validate(spec, catalog)

    fun add(spec: WidgetSpec) {
        appScope.launch { dashboard.addUserWidget(spec) }
    }

    companion object {
        val PRESETS = listOf("kpi", "progress", "bar", "line", "countdown")
        val CHARTS = setOf("bar", "line")
        const val TREND_BUCKETS = 4
        val RANGES: Map<String, List<String>> = mapOf(
            "kpi" to listOf("today", "yesterday", "this_week", "days:7"),
            "progress" to listOf("today", "yesterday", "this_week", "days:7"),
            "bar" to listOf("days:7", "days:14", "this_week", "today"),
            "line" to listOf("today", "days:7", "this_week"),
            "countdown" to listOf("today"),
        )

        fun compatible(preset: String, m: MetricDescriptor): Boolean =
            if (preset == "countdown") m.unit == Units.EPOCH_MILLISECOND else m.unit != Units.EPOCH_MILLISECOND

        private fun defaultUnit(preset: String, unit: String): String? = when {
            unit == Units.MILLISECOND && preset == "progress" -> "min"
            unit == Units.RATIO -> "%"
            else -> null
        }

        private fun defaultBucket(preset: String, range: String): Bucket? = when {
            preset !in CHARTS -> null
            range == "today" || range == "yesterday" -> Bucket.HALF_HOUR
            else -> Bucket.DAY
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddWidgetScreen(onDone: () -> Unit, viewModel: AddWidgetViewModel = hiltViewModel()) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    val language = locale.toLanguageTag()
    val session = viewModel.session
    if (session == null) {
        Text(stringResource(R.string.wizard_no_session), modifier = Modifier.padding(16.dp))
        return
    }
    val metric = viewModel.metric(s.metric)
    val spec = remember(s) { viewModel.spec(s) }
    val validation = remember(spec) { spec?.let(viewModel::validate) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Section(R.string.wizard_page) {
            Chips("page", WidgetSpec.PAGES.map { it to stringResource(pageLabel(it)) }, s.page) { p -> viewModel.update { it.copy(page = p) } }
        }
        Section(R.string.wizard_type) {
            Chips("preset", AddWidgetViewModel.PRESETS.map { it to stringResource(presetLabel(it)) }, s.preset, viewModel::selectPreset)
        }
        Section(R.string.wizard_metric) {
            MetricPicker(metric, viewModel.metrics(s.preset), language) { viewModel.selectMetric(it, language) }
        }
        if (metric != null) {
            OutlinedTextField(
                value = s.title, onValueChange = { t -> viewModel.update { it.copy(title = t) } }, singleLine = true,
                label = { Text(stringResource(R.string.wizard_title_field)) }, modifier = Modifier.fillMaxWidth().testTag("wizardTitle"),
            )
            Section(R.string.wizard_range) {
                Chips("range", AddWidgetViewModel.RANGES.getValue(s.preset).map { it to stringResource(rangeLabel(it)) }, s.range, viewModel::selectRange)
            }
            if (s.preset in AddWidgetViewModel.CHARTS) {
                Section(R.string.wizard_bucket) {
                    Chips("bucket", listOf(Bucket.HALF_HOUR, Bucket.HOUR, Bucket.DAY).map { it.label to stringResource(bucketLabel(it)) }, s.bucket?.label) { b ->
                        viewModel.update { it.copy(bucket = Bucket.entries.first { e -> e.label == b }) }
                    }
                }
                Section(R.string.wizard_lines) {
                    androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = s.trend, onClick = { viewModel.update { it.copy(trend = !it.trend) } }, label = { Text(stringResource(R.string.wizard_trend)) }, modifier = Modifier.testTag("wizard_trend"))
                        FilterChip(selected = s.averageLine, onClick = { viewModel.update { it.copy(averageLine = !it.averageLine) } }, label = { Text(stringResource(R.string.wizard_average)) }, modifier = Modifier.testTag("wizard_average"))
                    }
                }
            }
            if (metric.aggregations.size > 1) {
                Section(R.string.wizard_aggregation) {
                    Chips("agg", metric.aggregations.sortedBy { it.ordinal }.map { it.name to stringResource(aggregationLabel(it)) }, s.agg?.name) { a ->
                        viewModel.update { it.copy(agg = Aggregation.valueOf(a)) }
                    }
                }
            }
            val units = DisplayUnits.choicesFor(metric.unit)
            if (units.size > 1) {
                Section(R.string.wizard_unit) {
                    Chips("unit", listOf(AUTO to stringResource(R.string.wizard_auto)) + units.map { it to ValueFormat.unitLabel(it, locale) }, s.unit ?: AUTO) { u ->
                        viewModel.update { it.copy(unit = u.takeIf { v -> v != AUTO }) }
                    }
                }
            }
            if (s.preset == "kpi") {
                Section(R.string.wizard_compare) {
                    Chips(
                        "compare", listOf(NONE to stringResource(R.string.wizard_none), "yesterday" to stringResource(R.string.range_yesterday), "last_week" to stringResource(R.string.wizard_last_week)),
                        s.compareTo ?: NONE,
                    ) { c -> viewModel.update { it.copy(compareTo = c.takeIf { v -> v != NONE }) } }
                }
            }
            if (s.preset == "kpi" || s.preset == "progress") {
                Section(R.string.wizard_better) {
                    Chips(
                        "better", listOf(NONE to stringResource(R.string.wizard_none), "higher" to stringResource(R.string.wizard_higher), "lower" to stringResource(R.string.wizard_lower)),
                        s.better ?: NONE,
                    ) { b -> viewModel.update { it.copy(better = b.takeIf { v -> v != NONE }) } }
                }
            }
            if (s.preset == "progress") {
                OutlinedTextField(
                    value = s.goal, onValueChange = { g -> viewModel.update { it.copy(goal = g) } }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    label = { Text(stringResource(R.string.wizard_goal, ValueFormat.unitLabel(s.unit ?: metric.unit, locale))) },
                    modifier = Modifier.fillMaxWidth().testTag("wizardGoal"),
                )
            }
            Section(R.string.wizard_width) {
                Chips("span", listOf("1" to stringResource(R.string.wizard_half), "2" to stringResource(R.string.wizard_full)), s.span.toString()) { w ->
                    viewModel.update { it.copy(span = w.toInt()) }
                }
            }

            Text(stringResource(R.string.wizard_preview), style = MaterialTheme.typography.titleSmall)
            val previewWidth = Modifier.fillMaxWidth(if (s.span == 1) 0.5f else 1f)
            when (validation) {
                is WidgetValidation.Valid -> {
                    val flow = remember(validation.widget) { session.resolver.resolve(validation.widget) }
                    val state by flow.collectAsStateWithLifecycle(WidgetState.Loading)
                    WidgetCard(s.title, WidgetBody.Live(validation.widget, state), session.zone, previewWidth.testTag("wizardPreview"))
                }
                is WidgetValidation.Invalid -> WidgetCard(s.title, WidgetBody.Invalid(validation.errors), session.zone, previewWidth.testTag("wizardPreview"))
                null -> Unit
            }
            Button(
                onClick = { spec?.let { viewModel.add(it); onDone() } },
                enabled = validation is WidgetValidation.Valid,
                modifier = Modifier.fillMaxWidth().testTag("wizardAdd"),
            ) { Text(stringResource(R.string.wizard_add)) }
        }
    }
}

@Composable
private fun Section(@StringRes title: Int, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(group: String, options: List<Pair<String, String>>, selected: String?, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            FilterChip(
                selected = value == selected, onClick = { onSelect(value) }, label = { Text(label) },
                modifier = Modifier.testTag("chip_${group}_${value.replace(':', '_')}"),
            )
        }
    }
}

@Composable
private fun MetricPicker(selected: MetricDescriptor?, metrics: List<MetricDescriptor>, language: String, onSelect: (MetricDescriptor) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().testTag("wizardMetric")) {
        Text(selected?.let { "${it.displayName.resolve(language)} (${it.id.value})" } ?: stringResource(R.string.wizard_choose_metric))
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.wizard_choose_metric)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 440.dp).semantics { testTagsAsResourceId = true }) {
                    items(metrics, key = { it.id.value }) { m ->
                        Column(
                            Modifier.fillMaxWidth().clickable { onSelect(m); open = false }.padding(vertical = 8.dp).testTag("metric_${m.id.value}"),
                        ) {
                            Text(m.displayName.resolve(language), style = MaterialTheme.typography.bodyLarge)
                            Text("${m.id.value} · ${m.unit}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.debug_cancel)) } },
        )
    }
}

private const val AUTO = "auto"
private const val NONE = "none"

private fun presetLabel(preset: String): Int = when (preset) {
    "kpi" -> R.string.preset_kpi
    "progress" -> R.string.preset_progress
    "bar" -> R.string.preset_bar
    "line" -> R.string.preset_line
    else -> R.string.preset_countdown
}

private fun bucketLabel(bucket: Bucket): Int = when (bucket) {
    Bucket.HALF_HOUR -> R.string.bucket_half_hour
    Bucket.DAY -> R.string.bucket_day
    else -> R.string.bucket_hour
}

private fun pageLabel(page: String): Int = when (page) {
    WidgetSpec.ACTIVITY -> R.string.nav_activity
    WidgetSpec.HYDRATION -> R.string.nav_hydration
    WidgetSpec.STATISTICS -> R.string.nav_statistics
    else -> R.string.nav_home
}

private fun rangeLabel(range: String): Int = when (range) {
    "today" -> R.string.range_today
    "yesterday" -> R.string.range_yesterday
    "this_week" -> R.string.range_this_week
    "days:14" -> R.string.range_days14
    else -> R.string.range_days7
}

private fun aggregationLabel(agg: Aggregation): Int = when (agg) {
    Aggregation.SUM -> R.string.agg_sum
    Aggregation.AVG -> R.string.agg_avg
    Aggregation.MIN -> R.string.agg_min
    Aggregation.MAX -> R.string.agg_max
    Aggregation.LAST -> R.string.agg_last
    Aggregation.COUNT -> R.string.agg_count
}
