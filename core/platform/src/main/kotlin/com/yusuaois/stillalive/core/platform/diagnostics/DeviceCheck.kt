package com.yusuaois.stillalive.core.platform.diagnostics

import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import androidx.core.content.FileProvider
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.model.json.ModelJson
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.platform.sensors.AndroidSensorSource
import com.yusuaois.stillalive.core.platform.time.BootClock
import com.yusuaois.stillalive.core.sensing.diagnostics.DeviceCheckReport
import com.yusuaois.stillalive.core.sensing.diagnostics.DeviceInfo
import com.yusuaois.stillalive.core.sensing.diagnostics.MotionTest
import com.yusuaois.stillalive.core.sensing.diagnostics.PowerInfo
import com.yusuaois.stillalive.core.sensing.diagnostics.SamplingAnalysis
import com.yusuaois.stillalive.core.sensing.diagnostics.SensorEntry
import com.yusuaois.stillalive.core.sensing.diagnostics.StepCounterEvent
import com.yusuaois.stillalive.core.sensing.diagnostics.StepCounterSample
import com.yusuaois.stillalive.core.sensing.diagnostics.StepLatencyAnalysis
import com.yusuaois.stillalive.core.sensing.diagnostics.StepTest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import java.util.Locale

enum class DeviceCheckTask { MOTION, STEPS }

/** The check as shown on the debug page: the task in progress, the latest report and its file. */
data class DeviceCheckState(
    val running: DeviceCheckTask? = null,
    val runningSince: Long? = null,
    val report: DeviceCheckReport? = null,
    val file: File? = null,
    val error: String? = null,
)

/**
 * Device check: sensor list, background-execution state and two measurements with [AndroidSensorSource]'s
 * registration parameters (motion sampling quality, step-counter latency). Saves the report as JSON in `files/diagnostics/`.
 */
class DeviceCheck(
    private val context: Context,
    private val clock: Clock,
    private val wallTime: WallTimeSource,
    private val logger: Logger,
) {
    private val sensorManager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val powerManager: PowerManager? = context.getSystemService(PowerManager::class.java)
    val dir = File(context.filesDir, "diagnostics")
    private val stateFlow = MutableStateFlow(DeviceCheckState())

    val state: StateFlow<DeviceCheckState> = stateFlow.asStateFlow()

    /**
     * Runs one measurement in [scope] (not tied to a screen) and adds it to the current report; both measurements of a
     * session end up in the same file.
     */
    fun run(task: DeviceCheckTask, scope: CoroutineScope) {
        var started = false
        stateFlow.update { if (it.running != null) it else it.copy(running = task, runningSince = clock.now(), error = null).also { started = true } }
        if (!started) return
        scope.launch {
            try {
                val previous = stateFlow.value.report
                val base = baseReport().let { fresh -> if (previous == null) fresh else previous.copy(power = fresh.power) }
                val report = when (task) {
                    DeviceCheckTask.MOTION -> base.copy(motionTest = motionTest())
                    DeviceCheckTask.STEPS -> base.copy(stepTest = stepTest())
                }
                val file = save(report)
                stateFlow.update { it.copy(running = null, runningSince = null, report = report, file = file) }
            } catch (e: CancellationException) {
                stateFlow.update { it.copy(running = null, runningSince = null) }
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Device check failed", e)
                stateFlow.update { it.copy(running = null, runningSince = null, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    val appVersion: String
        get() = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"

    fun deviceInfo() = DeviceInfo(
        manufacturer = Build.MANUFACTURER,
        brand = Build.BRAND,
        model = Build.MODEL,
        device = Build.DEVICE,
        androidRelease = Build.VERSION.RELEASE,
        sdk = Build.VERSION.SDK_INT,
        buildDisplay = Build.DISPLAY,
        buildIncremental = Build.VERSION.INCREMENTAL,
        securityPatch = Build.VERSION.SECURITY_PATCH,
    )

    fun power(): PowerInfo {
        val activity = context.getSystemService(ActivityManager::class.java)
        val usage = context.getSystemService(UsageStatsManager::class.java)
        return PowerInfo(
            ignoringBatteryOptimizations = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true,
            powerSaveMode = powerManager?.isPowerSaveMode == true,
            backgroundRestricted = if (Build.VERSION.SDK_INT >= 28) activity?.isBackgroundRestricted else null,
            standbyBucket = if (Build.VERSION.SDK_INT >= 28) usage?.appStandbyBucket?.let(::bucketName) else null,
            deviceIdle = powerManager?.isDeviceIdleMode == true,
            interactive = powerManager?.isInteractive == true,
        )
    }

    fun sensors(): List<SensorEntry> = sensorManager?.getSensorList(Sensor.TYPE_ALL).orEmpty().map { s ->
        SensorEntry(
            type = s.type, typeName = s.stringType, name = s.name, vendor = s.vendor, version = s.version,
            reportingMode = when (s.reportingMode) {
                Sensor.REPORTING_MODE_CONTINUOUS -> "continuous"
                Sensor.REPORTING_MODE_ON_CHANGE -> "on-change"
                Sensor.REPORTING_MODE_ONE_SHOT -> "one-shot"
                Sensor.REPORTING_MODE_SPECIAL_TRIGGER -> "special-trigger"
                else -> "unknown"
            },
            wakeUp = s.isWakeUpSensor,
            maxRateHz = if (s.reportingMode == Sensor.REPORTING_MODE_CONTINUOUS && s.minDelay > 0) Math.round(1e8 / s.minDelay) / 100.0 else null,
            minDelayUs = s.minDelay, maxDelayUs = s.maxDelay,
            fifoMaxEvents = s.fifoMaxEventCount, fifoReservedEvents = s.fifoReservedEventCount,
            resolution = s.resolution, maximumRange = s.maximumRange, powerMa = s.power,
        )
    }

    /** Static part of the report: device, sensors, power state. */
    fun baseReport(): DeviceCheckReport {
        val m = sensorManager
        return DeviceCheckReport(
            createdAt = clock.now(), zone = clock.zone.id, appVersion = appVersion, device = deviceInfo(),
            hasAccelerometer = m?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null,
            hasGyroscope = m?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null,
            hasStepCounter = m?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null,
            hasStepDetector = m?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null,
            hasWakeUpAccelerometer = m?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true) != null,
            power = power(), sensors = sensors(),
        )
    }

    /** Accelerometer and gyroscope for [duration], registered exactly like the live source. */
    suspend fun motionTest(duration: Duration = 60.seconds): MotionTest {
        val m = sensorManager ?: error("no SensorManager")
        val acc = m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: error("no accelerometer")
        val gyro = m.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val startedAt = clock.now()
        val screenOn = powerManager?.isInteractive == true
        val accLog = EventLog()
        val gyroLog = EventLog()
        measure(listOfNotNull(acc to accLog, gyro?.let { it to gyroLog }), AndroidSensorSource.SAMPLING_PERIOD_US, duration)
        return MotionTest(
            startedAt = startedAt, durationS = duration.inWholeMilliseconds / 1000.0,
            samplingPeriodUs = AndroidSensorSource.SAMPLING_PERIOD_US, maxReportLatencyUs = AndroidSensorSource.MAX_REPORT_LATENCY_US,
            screenOnAtStart = screenOn, wakeLockHeld = true,
            acc = SamplingAnalysis.analyze(accLog.events(), accLog.arrivals()),
            gyro = gyro?.let { SamplingAnalysis.analyze(gyroLog.events(), gyroLog.arrivals()) },
        ).also { logger.info(TAG, "Motion test: acc ${it.acc?.meanRateHz} Hz, gyro ${it.gyro?.meanRateHz} Hz") }
    }

    /**
     * Step counter (registered like the live source) and, as the reference for when steps happen, the step detector,
     * for [duration] — the user walks, then stands. Null without a step counter; needs ACTIVITY_RECOGNITION.
     */
    suspend fun stepTest(duration: Duration = 120.seconds): StepTest? {
        val m = sensorManager ?: return null
        val counter = m.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return null
        val detector = m.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        val startedAt = clock.now()
        val counterLog = EventLog()
        val detectorLog = EventLog()
        val start = BootClock.elapsedRealtimeNanos()
        measure(
            listOfNotNull(counter to counterLog, detector?.let { it to detectorLog }), SensorManager.SENSOR_DELAY_NORMAL, duration,
            latencyFor = { if (it.type == Sensor.TYPE_STEP_DETECTOR) 0 else AndroidSensorSource.MAX_REPORT_LATENCY_US },
        )
        val end = BootClock.elapsedRealtimeNanos()
        val counterEvents = counterLog.snapshot().map { StepCounterEvent(it.event, it.arrival, it.value.toLong()) }
        fun sinceStart(nanos: Long) = Math.round((nanos - start) / 1e6) / 1000.0
        return StepTest(
            startedAt = startedAt, samplingPeriodUs = NORMAL_PERIOD_US, maxReportLatencyUs = AndroidSensorSource.MAX_REPORT_LATENCY_US,
            wakeLockHeld = true,
            stats = StepLatencyAnalysis.analyze(start, end, detector?.let { detectorLog.events() }, counterEvents),
            counterEvents = counterEvents.map { StepCounterSample(sinceStart(it.eventNanos), sinceStart(it.arrivalNanos), it.value) },
            detectorTimesS = detector?.let { detectorLog.events().map(::sinceStart) },
        ).also { logger.info(TAG, "Step test: ${it.stats}") }
    }

    fun save(report: DeviceCheckReport): File {
        dir.mkdirs()
        val name = "device-check-" + FILE_TIME.format(Instant.ofEpochMilli(report.createdAt).atZone(clock.zone)) + ".json"
        return File(dir, name).also { it.writeText(PrettyJson.encodeToString(DeviceCheckReport.serializer(), report)) }
    }

    fun shareIntent(file: File): Intent = DiagnosticsFiles.shareIntent(context, file)

    private suspend fun measure(
        sensors: List<Pair<Sensor, EventLog>>, samplingPeriodUs: Int, duration: Duration,
        latencyFor: (Sensor) -> Int = { AndroidSensorSource.MAX_REPORT_LATENCY_US },
    ) {
        val m = sensorManager ?: return
        val thread = HandlerThread("device-check").apply { start() }
        val logs = sensors.associate { (sensor, log) -> sensor.type to log }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                logs[event.sensor.type]?.add(event.timestamp, BootClock.elapsedRealtimeNanos(), event.values[0])
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        val wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StillAlive:device-check")
        try {
            wakeLock?.acquire(duration.inWholeMilliseconds + 30_000)
            for ((sensor, _) in sensors) m.registerListener(listener, sensor, samplingPeriodUs, latencyFor(sensor), Handler(thread.looper))
            wallTime.sleep(duration)
            m.flush(listener)
            wallTime.sleep(1.seconds)
        } finally {
            m.unregisterListener(listener)
            thread.quitSafely()
            if (wakeLock?.isHeld == true) wakeLock.release()
        }
    }

    /** Thread-safe growable log of (sensor timestamp, arrival, first value). */
    private class EventLog {
        data class Entry(val event: Long, val arrival: Long, val value: Float)

        private val entries = ArrayList<Entry>(4096)

        @Synchronized
        fun add(event: Long, arrival: Long, value: Float) {
            entries += Entry(event, arrival, value)
        }

        @Synchronized
        fun snapshot(): List<Entry> = entries.toList()

        fun events(): LongArray = snapshot().map { it.event }.toLongArray()
        fun arrivals(): LongArray = snapshot().map { it.arrival }.toLongArray()
    }

    private companion object {
        const val TAG = "device-check"
        /** SENSOR_DELAY_NORMAL (the live source's step-counter rate) in µs. */
        const val NORMAL_PERIOD_US = 200_000
        val FILE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)

        fun bucketName(bucket: Int): String = when (bucket) {
            5 -> "EXEMPTED" // STANDBY_BUCKET_EXEMPTED (hidden API): exempt from battery optimisation
            UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "ACTIVE"
            UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "WORKING_SET"
            UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "FREQUENT"
            UsageStatsManager.STANDBY_BUCKET_RARE -> "RARE"
            45 -> "RESTRICTED" // STANDBY_BUCKET_RESTRICTED, API 30
            else -> "BUCKET_$bucket"
        }
    }
}

internal val PrettyJson = kotlinx.serialization.json.Json(ModelJson) {
    prettyPrint = true
    encodeDefaults = true
    explicitNulls = true
}

/** Shares files under `files/diagnostics/` through the share sheet via the app's FileProvider. */
object DiagnosticsFiles {
    fun shareIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/json")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, file.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
