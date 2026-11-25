package com.yusuaois.stillalive.feature.export

import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.ExportPeriod
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.pluginapi.ExportReader
import com.yusuaois.stillalive.core.pluginapi.ExportedMetric
import com.yusuaois.stillalive.core.pluginapi.SessionRealm
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToLong

/** One closed time bucket `[from, to)` (epoch ms) as it is sent: telemetry key → value. */
data class ExportBucket(val from: Long, val to: Long, val values: Map<String, Double>)

/**
 * Builds the export messages: telemetry `[{"ts": <bucket start>, "values": {"bucketMin": 15, "steps": 812, …}}, …]`.
 * Durations in minutes, ratios as fractions; empty sums are 0, other empty values are left out. Day metrics carry
 * the value of the local day up to the end of the bucket.
 */
object ExportMessages {
    private val json = Json { prettyPrint = false }
    private val pretty = Json { prettyPrint = true }

    /** Reads the bucket `[from, to)` through the exporter's only data access, the [ExportReader]. */
    suspend fun read(reader: ExportReader, from: Long, to: Long, zone: ZoneId, metrics: List<ExportedMetric> = reader.metrics()): ExportBucket {
        val dayStart = Instant.ofEpochMilli(to - 1).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val values = LinkedHashMap<String, Double>()
        for (m in metrics) {
            val raw = when (m.period) {
                ExportPeriod.BUCKET -> reader.aggregate(m.id, from, to)
                ExportPeriod.DAY -> reader.aggregate(m.id, dayStart, to)
                ExportPeriod.CHANGE -> continue
            }
            convert(m, raw)?.let { values[m.key] = it }
        }
        return ExportBucket(from, to, values)
    }

    private fun convert(m: ExportedMetric, raw: Double?): Double? {
        val v = raw ?: if (m.aggregation == Aggregation.SUM || m.aggregation == Aggregation.COUNT) 0.0 else return null
        return when (m.unit) {
            Units.MILLISECOND -> round(v / 60_000.0, 10.0)
            Units.RATIO -> round(v, 1_000.0)
            else -> round(v, 10.0)
        }
    }

    private fun round(v: Double, factor: Double) = (v * factor).roundToLong() / factor

    private fun number(v: Double): JsonPrimitive = if (v == Math.rint(v) && kotlin.math.abs(v) < 1e15) JsonPrimitive(v.toLong()) else JsonPrimitive(v)

    /** An alert value (CHANGE period), sent at once: `[{"ts": <now>, "values": {"safetyAlertSince": 1795…}}]`. */
    fun alertJson(at: Long, key: String, value: Double): String =
        json.encodeToString(kotlinx.serialization.json.JsonArray.serializer(), buildJsonArray {
            add(buildJsonObject {
                put("ts", at)
                put("values", buildJsonObject { put(key, number(value)) })
            })
        })

    fun telemetryJson(buckets: List<ExportBucket>, pretty: Boolean = false): String {
        val array = buildJsonArray {
            buckets.forEach { b ->
                add(
                    buildJsonObject {
                        put("ts", b.from)
                        put(
                            "values",
                            buildJsonObject {
                                put("bucketMin", (b.to - b.from) / 60_000)
                                b.values.forEach { (k, v) -> put(k, number(v)) }
                            },
                        )
                    },
                )
            }
        }
        return (if (pretty) this.pretty else json).encodeToString(kotlinx.serialization.json.JsonArray.serializer(), array)
    }

    /** Client attributes, sent after every connect: no name, no personal data — the department and technical fields. */
    fun attributes(config: ExportConfig, realm: SessionRealm, appVersion: String): JsonObject = buildJsonObject {
        put("department", config.department)
        put("bucketMin", config.bucket.inWholeMinutes)
        put("schema", ExportDefaults.SCHEMA)
        put("realm", realm.name)
        put("client", "StillAlive $appVersion")
    }

    fun attributesJson(config: ExportConfig, realm: SessionRealm, appVersion: String): String =
        json.encodeToString(JsonObject.serializer(), attributes(config, realm, appVersion))
}
