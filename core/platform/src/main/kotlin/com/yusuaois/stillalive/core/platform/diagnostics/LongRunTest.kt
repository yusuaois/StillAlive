package com.yusuaois.stillalive.core.platform.diagnostics

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.model.json.ModelJson
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.platform.time.BootClock
import com.yusuaois.stillalive.core.runtime.CoreIds
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.sensing.diagnostics.HeartbeatSample
import com.yusuaois.stillalive.core.sensing.diagnostics.LongRunAnalysis
import com.yusuaois.stillalive.core.sensing.diagnostics.LongRunReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.minutes
import java.util.Locale

/**
 * Long-run sensing test: one heartbeat per clock minute (actual run time, deep sleep, battery), resumed after process
 * death. [stop] reads interruptions from the LIVE `core.sensing.status` and writes `files/diagnostics/longrun-<start>.json`.
 */
class LongRunTest(
    private val context: Context,
    private val controller: RuntimeController,
    private val clock: Clock,
    private val appState: AppState,
    private val deviceCheck: DeviceCheck,
    private val logger: Logger,
    private val scope: CoroutineScope,
) {
    data class Active(val name: String, val startedAt: Long, val heartbeats: Int, val last: HeartbeatSample?)

    /** The running test, kept in `longrun-active.json` so that it survives process death. */
    private data class Persisted(val name: String, val startedAt: Long)

    private val dir = File(context.filesDir, "diagnostics")
    private val stateFile = File(dir, "longrun-active.json")
    private val lock = Any()
    private val activeFlow = MutableStateFlow<Active?>(null)
    private val reportFlow = MutableStateFlow<Pair<File, LongRunReport>?>(null)
    private var job: Job? = null

    val active: StateFlow<Active?> = activeFlow.asStateFlow()
    val lastReport: StateFlow<Pair<File, LongRunReport>?> = reportFlow.asStateFlow()

    /** Call once at process start: resumes a test that was running when the process died. */
    fun resume() {
        val persisted = synchronized(lock) { readState() } ?: run { loadLatestReport(); return }
        logger.info(TAG, "Resuming long-run test ${persisted.name} after a process start")
        begin(persisted, processStart = true)
    }

    /** Starts a test; false if one is running already. */
    fun start(): Boolean = synchronized(lock) {
        if (activeFlow.value != null) return false
        dir.mkdirs()
        val startedAt = clock.now()
        val persisted = Persisted("longrun-" + FILE_TIME.format(Instant.ofEpochMilli(startedAt).atZone(clock.zone)), startedAt)
        stateFile.writeText(buildJsonObject { put("name", persisted.name); put("startedAt", persisted.startedAt) }.toString())
        samplesFile(persisted.name).delete()
        begin(persisted, processStart = true)
        true
    }

    /** Ends the test and writes the report; null if none is running or the LIVE session is not available. */
    suspend fun stop(): Pair<File, LongRunReport>? {
        val current = activeFlow.value ?: return null
        val session = controller.session.value?.takeIf { it.realm == Realm.LIVE } ?: return null
        val endedAt = clock.now()
        synchronized(lock) {
            job?.cancel()
            job = null
            append(current.name, sample(endedAt, processStart = false))
        }
        val samples = readSamples(current.name)
        val range = TimeRange.Absolute(current.startedAt, endedAt)
        val summary = LongRunAnalysis.analyze(
            startedAt = current.startedAt, endedAt = endedAt,
            sensing = session.hub.segments(CoreIds.SENSING_STATUS, range),
            screen = session.hub.segments(CoreIds.SCREEN, range),
            samples = samples,
        )
        val report = LongRunReport(device = deviceCheck.deviceInfo(), appVersion = deviceCheck.appVersion, zone = clock.zone.id, summary = summary, samples = samples)
        val file = File(dir, "${current.name}.json")
        file.writeText(PrettyJson.encodeToString(LongRunReport.serializer(), report))
        synchronized(lock) {
            stateFile.delete()
            samplesFile(current.name).delete()
            activeFlow.value = null
        }
        reportFlow.value = file to report
        logger.info(TAG, "Long-run test ${current.name}: ${summary.durationH} h, ${summary.interruptionCount} interruptions, ${summary.batteryPercentPerHour} %/h")
        return file to report
    }

    fun shareIntent(file: File): Intent = DiagnosticsFiles.shareIntent(context, file)

    private fun begin(persisted: Persisted, processStart: Boolean) = synchronized(lock) {
        val first = sample(clock.now(), processStart)
        append(persisted.name, first)
        activeFlow.value = Active(persisted.name, persisted.startedAt, readSamples(persisted.name).size, first)
        job?.cancel()
        job = scope.launch {
            clock.ticks(1.minutes).collect { tick ->
                val s = sample(tick, processStart = false)
                synchronized(lock) {
                    append(persisted.name, s)
                    activeFlow.value = activeFlow.value?.let { it.copy(heartbeats = it.heartbeats + 1, last = s) }
                }
            }
        }
    }

    private fun sample(tick: Long, processStart: Boolean): HeartbeatSample {
        val battery = ContextCompat.registerReceiver(context, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val charge = context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            ?.takeIf { it != Int.MIN_VALUE && it > 0 }
        return HeartbeatSample(
            tick = tick, at = clock.now(), elapsedMs = BootClock.elapsedRealtimeMs(), uptimeMs = BootClock.uptimeMs(),
            batteryPercent = if (level >= 0 && scale > 0) level * 100.0 / scale else null,
            chargeCounterUah = charge?.toLong(), plugged = plugged, processStart = processStart,
            wakeLock = appState.cpuWakeLock.value,
        )
    }

    private fun samplesFile(name: String) = File(dir, "$name.samples.jsonl")

    private fun append(name: String, sample: HeartbeatSample) {
        samplesFile(name).appendText(ModelJson.encodeToString(HeartbeatSample.serializer(), sample) + "\n")
    }

    private fun readSamples(name: String): List<HeartbeatSample> = samplesFile(name).takeIf { it.exists() }?.readLines().orEmpty()
        .filter { it.isNotBlank() }
        .mapNotNull { line -> runCatching { ModelJson.decodeFromString(HeartbeatSample.serializer(), line) }.getOrNull() }

    private fun readState(): Persisted? = stateFile.takeIf { it.exists() }?.let { f ->
        runCatching {
            val json = ModelJson.parseToJsonElement(f.readText()).jsonObject
            Persisted(json.getValue("name").jsonPrimitive.content, json.getValue("startedAt").jsonPrimitive.long)
        }.getOrNull()
    }

    private fun loadLatestReport() {
        val latest = dir.listFiles { f -> f.name.startsWith("longrun-") && f.name.endsWith(".json") && f != stateFile }
            .orEmpty().maxByOrNull { it.name } ?: return
        runCatching { ModelJson.decodeFromString(LongRunReport.serializer(), latest.readText()) }.getOrNull()?.let { reportFlow.value = latest to it }
    }

    private companion object {
        const val TAG = "longrun"
        val FILE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)
    }
}
