package com.yusuaois.stillalive.core.ui.widget

import com.yusuaois.stillalive.core.model.data.FieldSpec
import kotlinx.serialization.json.booleanOrNull
import com.yusuaois.stillalive.core.model.widget.WidgetOptions
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.model.data.Bucket
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.data.StateSegment
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.query.BucketValue
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.MetricSeries
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.model.widget.DisplayUnits
import com.yusuaois.stillalive.core.model.widget.ParsedWidget
import com.yusuaois.stillalive.core.model.widget.WidgetBinding
import com.yusuaois.stillalive.core.model.widget.WidgetButton
import com.yusuaois.stillalive.core.model.widget.WidgetPresets
import java.time.Instant
import java.time.LocalDate
import com.yusuaois.stillalive.core.pluginapi.DataReader
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

sealed interface WidgetState {
    data object Loading : WidgetState
    data class Ready(val data: WidgetData) : WidgetState
    data class Failed(val message: String) : WidgetState
}

/** What a preset renders; values stay in canonical units, formatting happens in the composables. */
sealed interface WidgetData {
    data class Status(
        val descriptor: StateDescriptor?,
        val value: String?,
        val since: Long?,
        val confidence: Float?,
        val detail: LocalizedText?,
        val sensing: Boolean?,
        val now: Long,
    ) : WidgetData

    data class Kpi(val unit: String, val value: Double?, val previous: Double?) : WidgetData

    data class Progress(val unit: String, val value: Double?, val goal: Double?) : WidgetData

    data class Series(
        val unit: String,
        val bucket: Bucket,
        val lines: List<SeriesLine>,
        val markers: List<Long> = emptyList(),
        val markerLabel: LocalizedText? = null,
        val now: Long = 0,
    ) : WidgetData

    data class Timeline(val descriptor: StateDescriptor?, val from: Long, val to: Long, val segments: List<StateSegment>, val now: Long) : WidgetData

    data class Countdown(val target: Long?, val now: Long) : WidgetData

    data class EventList(val events: List<Event>, val descriptors: Map<EventType, EventDescriptor>) : WidgetData

    /**
     * `pivot`: [cells] per (row, column): the mean of the value field (the share of events with value 1 or true) and
     * the number of events. Rows and columns in the order of the fields' enum values, with their labels.
     */
    data class Pivot(
        val rows: List<String>,
        val columns: List<String>,
        val cells: Map<Pair<String, String>, Pair<Double, Int>>,
        val rowLabels: Map<String, LocalizedText> = emptyMap(),
        val columnLabels: Map<String, LocalizedText> = emptyMap(),
    ) : WidgetData

    data class Actions(val buttons: List<WidgetButton>) : WidgetData

    /** One local day (`day_summary`): [shift] days from today, with the values of that whole day. */
    data class DaySummary(val date: LocalDate, val shift: Int, val items: List<SummaryItem>) : WidgetData

    /** One row per day (`table`), oldest first; [now] marks the running day. */
    data class Table(val days: List<BucketValue>, val columns: List<TableColumn>, val now: Long) : WidgetData
}

data class SummaryItem(val label: LocalizedText, val unit: String, val display: String?, val value: Double?)

data class TableColumn(val label: LocalizedText, val unit: String, val display: String?, val values: List<Double?>)

data class SeriesLine(val name: LocalizedText, val buckets: List<BucketValue>)

/**
 * Turns a validated widget into live data from the [DataReader], with "now" from the session [clock]. [wallTime] only
 * paces UI refreshes of time-dependent text, so a fast replay does not recompose many times a second.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WidgetResolver(private val reader: DataReader, private val clock: Clock, private val wallTime: WallTimeSource) {

    /** [day]: the day a `day_summary` shows, relative to today (the card's date selection). */
    fun resolve(widget: ParsedWidget, day: Int = widget.options.day): Flow<WidgetState> = data(widget, day)
        .map<WidgetData, WidgetState> { WidgetState.Ready(it) }
        .onStart { emit(WidgetState.Loading) }
        .catch { e -> emit(WidgetState.Failed(e.message ?: e.toString())) }

    private fun data(w: ParsedWidget, day: Int): Flow<WidgetData> = when (w.spec.preset) {
        "status" -> status(w.binding("value") as WidgetBinding.State)
        "kpi" -> kpi(w)
        "progress" -> progress(w)
        "line", "bar" -> series(w.metrics("series"), w.binding("markers") as WidgetBinding.Events?)
        "timeline" -> timeline(w.binding("value") as WidgetBinding.State)
        "countdown" -> countdown(w.metric("target")!!)
        "list" -> list(w.binding("events") as WidgetBinding.Events)
        "actions" -> flowOf(WidgetData.Actions(w.options.buttons))
        "day_summary" -> daySummary(w.bindings.getValue("items").map { it as WidgetBinding.Metric }, day)
        "table" -> table(w.bindings.getValue("columns").map { it as WidgetBinding.Metric })
        "pivot" -> pivot(w.binding("events") as WidgetBinding.Events, w.options)
        else -> flow { throw IllegalArgumentException("Unknown preset ${w.spec.preset}") }
    }

    private fun status(b: WidgetBinding.State): Flow<WidgetData> {
        val catalog = reader.catalog()
        val descriptor = catalog.state(b.state)
        val pulse = pulse(1.seconds)
        return if (b.state.value == POSTURE_STATE) {
            val classes = catalog.state(StateId(ACTIVITY_CLASS_STATE))
            combine(reader.posture(), pulse) { p, _ ->
                WidgetData.Status(
                    descriptor, p.posture.name, p.since, p.confidence,
                    classes?.values?.firstOrNull { it.id == p.activityClass.name }?.label, p.sensing, clock.now(),
                )
            }
        } else {
            combine(reader.state(b.state), pulse) { s, _ -> WidgetData.Status(descriptor, s.value, s.since, s.confidence, null, null, clock.now()) }
        }
    }

    private fun kpi(w: ParsedWidget): Flow<WidgetData> {
        val q = w.metric("value")!!
        val compare = w.options.compareTo?.let { c -> q.copy(offset = (q.offset ?: Duration.ZERO) + c.offset) }
        val previous: Flow<MetricSeries?> = compare?.let { reader.observe(it) } ?: flowOf(null)
        return combine(reader.observe(q), previous) { current, before -> WidgetData.Kpi(current.unit, current.value, before?.value) }
    }

    private fun progress(w: ParsedWidget): Flow<WidgetData> {
        val q = w.metric("value")!!
        val goal: Flow<MetricSeries?> = w.metric("goal")?.let { reader.observe(it) } ?: flowOf(null)
        return combine(reader.observe(q), goal) { value, g ->
            val fixed = w.options.goal?.let { DisplayUnits.toCanonical(it, value.unit, w.options.unit) }
            WidgetData.Progress(value.unit, value.value, g?.value ?: fixed)
        }
    }

    private fun series(queries: List<MetricQuery>, markers: WidgetBinding.Events?): Flow<WidgetData> {
        val catalog = reader.catalog()
        val markerLabel = markers?.filter?.takeIf { !it.isPrefix }?.let { catalog.event(EventType(it.type))?.displayName }
        val markerTimes: Flow<List<Long>> = markers?.let { m ->
            merge(flowOf(Unit), reader.eventChanges(m.filter)).conflate().mapLatest {
                reader.events(m.filter, m.range, WidgetPresets.MAX_LIST_LIMIT * 4).map { it.at }
            }
        } ?: flowOf(emptyList())
        val lines = combine(queries.map { reader.observe(it) }) { it.toList() }
        return combine(lines, markerTimes) { results, times ->
            WidgetData.Series(
                unit = results.first().unit,
                bucket = queries.first().bucket!!,
                lines = results.mapIndexed { i, s -> SeriesLine(catalog.metric(queries[i].metric)?.displayName ?: LocalizedText.verbatim(queries[i].metric.value), s.buckets) },
                markers = times.filter { t -> results.first().let { t >= it.from && t < it.to } },
                markerLabel = markerLabel,
                now = clock.now(),
            )
        }
    }

    private fun daySummary(items: List<WidgetBinding.Metric>, day: Int): Flow<WidgetData> {
        val catalog = reader.catalog()
        val zone = clock.zone
        val date = Instant.ofEpochMilli(clock.now()).atZone(zone).toLocalDate().plusDays(day.toLong())
        val from = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = minOf(date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), clock.now() + 1)
        val flows = items.map { item -> reader.observe(item.query.copy(range = TimeRange.Absolute(from, maxOf(to, from + 1)), offset = null)) }
        return combine(flows) { results ->
            WidgetData.DaySummary(
                date, day,
                results.mapIndexed { i, s ->
                    val item = items[i]
                    SummaryItem(item.label ?: catalog.metric(item.query.metric)?.displayName ?: LocalizedText.verbatim(item.query.metric.value), s.unit, item.unit, s.value)
                },
            )
        }
    }

    private fun table(columns: List<WidgetBinding.Metric>): Flow<WidgetData> {
        val catalog = reader.catalog()
        return combine(columns.map { reader.observe(it.query) }) { results ->
            val days = results.first().buckets.map { BucketValue(it.start, it.end, null) }
            WidgetData.Table(
                days,
                results.mapIndexed { i, s ->
                    val c = columns[i]
                    val byStart = s.buckets.associate { it.start to it.value }
                    TableColumn(c.label ?: catalog.metric(c.query.metric)?.displayName ?: LocalizedText.verbatim(c.query.metric.value), s.unit, c.unit, days.map { byStart[it.start] })
                },
                clock.now(),
            )
        }
    }

    private fun timeline(b: WidgetBinding.State): Flow<WidgetData> {
        val range = b.range ?: TimeRange.Today
        val descriptor = reader.catalog().state(b.state)
        return merge(flowOf(Unit), reader.state(b.state).drop(1).map { }, pulse(1.seconds)).conflate().mapLatest {
            val now = clock.now()
            val (from, to) = TimeRange.resolve(range, null, now, clock.zone)
            WidgetData.Timeline(descriptor, from, minOf(to, now), reader.segments(b.state, range), now)
        }.distinctUntilChanged()
    }

    private fun countdown(q: MetricQuery): Flow<WidgetData> =
        combine(reader.observe(q), pulse(1.seconds)) { target, _ ->
            WidgetData.Countdown(target.value?.toLong()?.takeIf { it > 0 }, clock.now())
        }.distinctUntilChanged { a, b -> a.target == b.target && a.now / 1_000 == b.now / 1_000 }

    private fun list(b: WidgetBinding.Events): Flow<WidgetData> {
        val catalog = reader.catalog()
        return merge(flowOf(Unit), reader.eventChanges(b.filter)).conflate().mapLatest {
            val events = reader.events(b.filter, b.range, b.limit).asReversed()
            WidgetData.EventList(events, events.map { it.type }.distinct().mapNotNull { t -> catalog.event(t)?.let { t to it } }.toMap())
        }
    }

    private fun pivot(b: WidgetBinding.Events, options: WidgetOptions): Flow<WidgetData> {
        val descriptor = if (b.filter.isPrefix) null else reader.catalog().event(EventType(b.filter.type))
        val rowSpec = descriptor?.fields?.firstOrNull { it.name == options.rows }
        val columnSpec = descriptor?.fields?.firstOrNull { it.name == options.columns }
        fun ordered(keys: Collection<String>, spec: FieldSpec?) =
            keys.sortedWith(compareBy<String> { spec?.enumValues?.indexOf(it)?.takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }.thenBy { it })
        fun field(e: Event, name: String?) = (e.payload[name ?: ""] as? JsonPrimitive)?.contentOrNull
        fun value(e: Event): Double? = (e.payload[options.value ?: ""] as? JsonPrimitive)?.let { p -> p.booleanOrNull?.let { if (it) 1.0 else 0.0 } ?: p.doubleOrNull }
        return merge(flowOf(Unit), reader.eventChanges(b.filter)).conflate().mapLatest {
            val groups = reader.events(b.filter, b.range, b.limit).groupBy { field(it, options.rows).orEmpty() to field(it, options.columns).orEmpty() }
            WidgetData.Pivot(
                rows = ordered(groups.keys.map { it.first }.toSet(), rowSpec),
                columns = ordered(groups.keys.map { it.second }.toSet(), columnSpec),
                cells = groups.mapValues { (_, es) ->
                    val values = es.mapNotNull(::value)
                    (if (values.isEmpty()) 0.0 else values.average()) to es.size
                },
                rowLabels = rowSpec?.enumLabels.orEmpty(),
                columnLabels = columnSpec?.enumLabels.orEmpty(),
            )
        }
    }

    /** Real-time pacing of UI refreshes; the values shown always come from the session clock. */
    private fun pulse(period: Duration): Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            wallTime.sleep(period)
        }
    }

    companion object {
        const val POSTURE_STATE = "core.activity.posture"
        const val ACTIVITY_CLASS_STATE = "core.activity.class"
    }
}
