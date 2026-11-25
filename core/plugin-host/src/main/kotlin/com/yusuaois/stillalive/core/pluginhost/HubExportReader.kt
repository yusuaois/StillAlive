package com.yusuaois.stillalive.core.pluginhost

import com.yusuaois.stillalive.core.datahub.DataHub
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.ExportPeriod
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.pluginapi.AccessDeniedException
import com.yusuaois.stillalive.core.pluginapi.ExportReader
import com.yusuaois.stillalive.core.pluginapi.ExportedMetric
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlin.time.Duration.Companion.days

/**
 * The [ExportReader] of an exporter plugin: only exportable metrics, with their default aggregation, over whole-minute
 * buckets of at least one minute. An exporter never sees a stream, a state, an event or a single value.
 */
internal class HubExportReader(private val hub: DataHub) : ExportReader {

    override fun metrics(): List<ExportedMetric> = hub.catalog().metrics
        .filter { it.export.allowed }
        .map { ExportedMetric(it.id, it.export.key, it.unit, it.defaultAggregation, it.export.period, it.export.condition) }
        .distinctBy { it.key }
        .sortedBy { it.key }

    override suspend fun aggregate(metric: MetricId, from: Long, to: Long): Double? {
        val descriptor = hub.catalog().metric(metric)?.takeIf { it.export.allowed && it.export.period != ExportPeriod.CHANGE }
            ?: throw AccessDeniedException("$metric is not exportable as an aggregate")
        if (from % MINUTE != 0L || to % MINUTE != 0L || to - from < ExportReader.MIN_BUCKET_MS) {
            throw AccessDeniedException("Export buckets are whole minutes and at least 1 min long")
        }
        return hub.query(MetricQuery(metric, TimeRange.Absolute(from, to), agg = descriptor.defaultAggregation)).value
    }

    override suspend fun current(metric: MetricId): Double? {
        hub.catalog().metric(metric)?.takeIf { it.export.allowed && it.export.period == ExportPeriod.CHANGE }
            ?: throw AccessDeniedException("$metric is not an exportable alert")
        return hub.query(MetricQuery(metric, TimeRange.Last(30.days), agg = Aggregation.LAST)).value
    }

    override fun changes(): Flow<MetricId> = hub.catalog().metrics
        .filter { it.export.allowed && it.export.period == ExportPeriod.CHANGE }
        .map { d -> hub.pointFlow(d.id).map { d.id } }
        .merge()

    private companion object {
        const val MINUTE = 60_000L
    }
}
