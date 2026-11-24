package com.yusuaois.stillalive.core.pluginapi

import com.yusuaois.stillalive.core.model.data.Aggregation

/** Provider for metrics with source `Custom`: evaluates one window [from, to) with the requested aggregation. */
fun interface MetricProvider {
    suspend fun evaluate(from: Long, to: Long, aggregation: Aggregation): Double?
}
