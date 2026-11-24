package com.yusuaois.stillalive.core.pluginapi

import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.ExportPeriod
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** The session a plugin runs in: real data or a replay of recorded data. */
enum class SessionRealm { LIVE, REPLAY }

/** A metric that may leave the device under the telemetry [key] ([com.yusuaois.stillalive.core.model.data.ExportPolicy]). */
data class ExportedMetric(
    val id: MetricId,
    val key: String,
    val unit: String,
    val aggregation: Aggregation,
    val period: ExportPeriod,
    val condition: LocalizedText? = null,
)

/**
 * Everything an [PluginKind.EXPORTER] plugin can read: aggregates of exportable metrics over whole-minute buckets of at
 * least [MIN_BUCKET_MS]. Streams, states, events and other metrics are out of reach by construction.
 */
interface ExportReader {
    /** The exportable metrics, sorted by key. */
    fun metrics(): List<ExportedMetric>

    /**
     * The aggregate (the metric's [ExportedMetric.aggregation]) of [metric] over `[from, to)`; null without data.
     * Throws [AccessDeniedException] for a metric that is not exportable or a range that is not a whole-minute bucket.
     */
    suspend fun aggregate(metric: MetricId, from: Long, to: Long): Double?

    /** The latest value of a [com.yusuaois.stillalive.core.model.data.ExportPeriod.CHANGE] metric (e.g. an active alert). */
    suspend fun current(metric: MetricId): Double? = throw AccessDeniedException("Only exporter plugins read export values")

    /** Emits whenever a CHANGE metric gets a new value, so that the exporter sends it at once. */
    fun changes(): Flow<MetricId> = emptyFlow()

    companion object {
        const val MIN_BUCKET_MS = 60_000L
    }
}

/** What a non-exporter plugin gets: nothing. */
object NoExportReader : ExportReader {
    override fun metrics(): List<ExportedMetric> = emptyList()
    override suspend fun aggregate(metric: MetricId, from: Long, to: Long): Double? =
        throw AccessDeniedException("Only exporter plugins read export aggregates")
}
