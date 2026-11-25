package com.yusuaois.stillalive.core.platform.sensors

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.platform.time.BootClock
import com.yusuaois.stillalive.core.sensing.source.SensorBatch
import com.yusuaois.stillalive.core.sensing.source.SensorChannel
import com.yusuaois.stillalive.core.sensing.source.SensorSource
import com.yusuaois.stillalive.core.sensing.source.TimeAnchor
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import java.util.concurrent.atomic.AtomicReference

/**
 * Real sensors: accelerometer (required), gyroscope, step counter/detector, proximity, screen, charging, battery and
 * [AudioSignals]. Samples at 50 Hz with up to 10 s FIFO batching on its own `HandlerThread`, emitting columnar batches.
 */
class AndroidSensorSource(
    private val context: Context,
    private val clock: Clock,
    private val logger: Logger,
    private val activityRecognitionGranted: () -> Boolean,
) : SensorSource {

    private val sensorManager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val acc: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyro: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val stepCounter: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
    private val stepDetector: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    private val proximity: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val audio: AudioManager? = context.getSystemService(AudioManager::class.java)

    override val id: String = "android"

    override val channels: Set<SensorChannel>
        get() = buildSet {
            if (acc != null) add(SensorChannel.ACC)
            if (gyro != null) add(SensorChannel.GYRO)
            if (stepCounter != null && activityRecognitionGranted()) add(SensorChannel.STEPS)
            if (stepDetector != null && activityRecognitionGranted()) add(SensorChannel.STEP_DETECTOR)
            if (proximity != null) add(SensorChannel.PROXIMITY)
            add(SensorChannel.SCREEN)
            add(SensorChannel.CHARGING)
            add(SensorChannel.BATTERY)
            if (audio != null) addAll(listOf(SensorChannel.CALL, SensorChannel.MEDIA, SensorChannel.HEADSET))
        }

    override val unavailable: Map<SensorChannel, String>
        get() = buildMap {
            if (acc == null) put(SensorChannel.ACC, "no_sensor")
            if (gyro == null) put(SensorChannel.GYRO, "no_sensor")
            when {
                stepCounter == null -> put(SensorChannel.STEPS, "no_sensor")
                !activityRecognitionGranted() -> put(SensorChannel.STEPS, "permission_denied")
            }
        }

    /** Describes the accelerometer and gyroscope (name, vendor, resolution, range, min delay) for a recording sidecar. */
    fun sensorInfo(): Map<String, Map<String, String>> = listOfNotNull(acc?.let { "acc" to it }, gyro?.let { "gyro" to it }).associate { (name, s) ->
        name to mapOf(
            "name" to s.name, "vendor" to s.vendor, "resolution" to s.resolution.toString(),
            "maximumRange" to s.maximumRange.toString(), "minDelayUs" to s.minDelay.toString(),
        )
    }

    override fun start(): Flow<SensorBatch> = callbackFlow {
        val manager = sensorManager
        if (manager == null || acc == null) {
            logger.warn(TAG, "No accelerometer: live sensing is not possible on this device")
            close()
            return@callbackFlow
        }
        val anchor = AtomicReference(newAnchor())
        val thread = HandlerThread("sensors").apply { start() }
        val handler = Handler(thread.looper)
        val accBuffer = SampleBuffer(SensorChannel.ACC)
        val gyroBuffer = SampleBuffer(SensorChannel.GYRO)

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                when (event.sensor.type) {
                    Sensor.TYPE_ACCELEROMETER -> accBuffer.add(event)?.let { trySend(it.toBatch(anchor.get())) }
                    Sensor.TYPE_GYROSCOPE -> gyroBuffer.add(event)?.let { trySend(it.toBatch(anchor.get())) }
                    Sensor.TYPE_STEP_COUNTER -> trySend(
                        SensorBatch.Steps(anchor.get().toEpochMs(event.timestamp).toLong(), event.values[0].toLong()),
                    )
                    Sensor.TYPE_STEP_DETECTOR -> trySend(SensorBatch.StepDetected(anchor.get().toEpochMs(event.timestamp).toLong()))
                    // A value below the maximum range is "near" (binary sensors report 0 or the maximum).
                    Sensor.TYPE_PROXIMITY -> trySend(
                        SensorBatch.DeviceState(
                            SensorChannel.PROXIMITY, anchor.get().toEpochMs(event.timestamp).toLong(),
                            if (event.values[0] < event.sensor.maximumRange) "NEAR" else "FAR",
                        ),
                    )
                }
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        manager.registerListener(listener, acc, SAMPLING_PERIOD_US, MAX_REPORT_LATENCY_US, handler)
        gyro?.let { manager.registerListener(listener, it, SAMPLING_PERIOD_US, MAX_REPORT_LATENCY_US, handler) }
        if (stepCounter != null && activityRecognitionGranted()) {
            manager.registerListener(listener, stepCounter, SensorManager.SENSOR_DELAY_NORMAL, MAX_REPORT_LATENCY_US, handler)
        }
        if (stepDetector != null && activityRecognitionGranted()) {
            manager.registerListener(listener, stepDetector, SensorManager.SENSOR_DELAY_NORMAL, MAX_REPORT_LATENCY_US, handler)
        }
        proximity?.let { manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL, handler) }

        var battery: String? = null
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val now = clock.now()
                when (intent.action) {
                    Intent.ACTION_BATTERY_CHANGED -> batteryFraction(intent)?.let { level ->
                        if (level != battery) {
                            battery = level
                            trySend(SensorBatch.DeviceState(SensorChannel.BATTERY, now, level))
                        }
                    }
                    Intent.ACTION_SCREEN_OFF -> trySend(SensorBatch.DeviceState(SensorChannel.SCREEN, now, "OFF"))
                    Intent.ACTION_SCREEN_ON -> trySend(SensorBatch.DeviceState(SensorChannel.SCREEN, now, screenState()))
                    Intent.ACTION_USER_PRESENT -> trySend(SensorBatch.DeviceState(SensorChannel.SCREEN, now, "UNLOCKED"))
                    Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED ->
                        trySend(SensorBatch.DeviceState(SensorChannel.CHARGING, now, chargingState()))
                    Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> anchor.set(newAnchor())
                }
            }
        }
        val filter = IntentFilter().apply {
            listOf(
                Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF, Intent.ACTION_USER_PRESENT, Intent.ACTION_POWER_CONNECTED,
                Intent.ACTION_POWER_DISCONNECTED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_BATTERY_CHANGED,
            ).forEach(::addAction)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val audioSignals = audio?.let { AudioSignals(it, handler, clock) { batch -> trySend(batch) } }
        audioSignals?.start()
        val now = clock.now()
        trySend(SensorBatch.DeviceState(SensorChannel.SCREEN, now, screenState()))
        trySend(SensorBatch.DeviceState(SensorChannel.CHARGING, now, chargingState()))
        logger.info(TAG, "Sensing started: acc=${acc.name}, gyro=${gyro?.name}, steps=${stepCounter?.name}, stepDetector=${stepDetector?.name}, proximity=${proximity?.name}")

        awaitClose {
            manager.unregisterListener(listener)
            context.unregisterReceiver(receiver)
            audioSignals?.stop()
            thread.quitSafely()
            logger.info(TAG, "Sensing stopped")
        }
    }.buffer(Channel.UNLIMITED)

    /** Pairs the injected clock's epoch time with the sensor time base (ns since boot). */
    private fun newAnchor() = TimeAnchor(clock.now(), BootClock.elapsedRealtimeNanos())

    private fun screenState(): String {
        val interactive = context.getSystemService(PowerManager::class.java)?.isInteractive == true
        val locked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        return when {
            !interactive -> "OFF"
            locked -> "ON"
            else -> "UNLOCKED"
        }
    }

    /** Battery charge 0–1 with two decimals (one point per percent), or null if the intent carries none. */
    private fun batteryFraction(intent: Intent): String? {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null
        return "%.2f".format(java.util.Locale.ROOT, level.toDouble() / scale)
    }

    private fun chargingState(): String {
        val battery = ContextCompat.registerReceiver(context, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        return when (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) {
            BatteryManager.BATTERY_PLUGGED_AC -> "AC"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "WIRELESS"
            BatteryManager.BATTERY_PLUGGED_DOCK -> "DOCK"
            else -> "UNPLUGGED"
        }
    }

    /** Collects samples of one channel into fixed-size columnar chunks (called on the sensor thread only). */
    private class SampleBuffer(private val channel: SensorChannel) {
        private var t = LongArray(CHUNK)
        private var xyz = FloatArray(CHUNK * 3)
        private var size = 0

        class Chunk(val channel: SensorChannel, val t: LongArray, val xyz: FloatArray) {
            fun toBatch(anchor: TimeAnchor) = SensorBatch.RawMotion(channel, t, xyz, anchor)
        }

        fun add(event: SensorEvent): Chunk? {
            t[size] = event.timestamp
            xyz[size * 3] = event.values[0]
            xyz[size * 3 + 1] = event.values[1]
            xyz[size * 3 + 2] = event.values[2]
            size++
            if (size < CHUNK) return null
            val chunk = Chunk(channel, t, xyz)
            t = LongArray(CHUNK)
            xyz = FloatArray(CHUNK * 3)
            size = 0
            return chunk
        }
    }

    companion object {
        private const val TAG = "sensors"
        /** 50 Hz. */
        const val SAMPLING_PERIOD_US = 20_000
        /** Up to 10 s of hardware FIFO batching. */
        const val MAX_REPORT_LATENCY_US = 10_000_000
        /** 0.5 s of samples per batch. */
        private const val CHUNK = 25
    }
}
