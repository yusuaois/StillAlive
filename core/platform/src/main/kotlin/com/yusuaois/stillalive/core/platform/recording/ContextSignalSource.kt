package com.yusuaois.stillalive.core.platform.recording

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.platform.time.BootClock
import com.yusuaois.stillalive.core.pluginapi.DataReader
import com.yusuaois.stillalive.core.runtime.CoreIds
import com.yusuaois.stillalive.core.sensing.recording.ContextSignal
import com.yusuaois.stillalive.core.sensing.recording.ContextTimeline
import com.yusuaois.stillalive.core.sensing.recording.ScreenState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/**
 * Context signals of a recording, without extra permissions: screen and charging from the DataHub, media playback
 * (polled every 1 s), proximity and light, plus vendor pocket and stationary/motion detectors as reference columns.
 */
class ContextSignalSource(
    private val context: Context,
    private val clock: Clock,
    private val wallTime: WallTimeSource,
    private val logger: Logger,
) {
    private val sensorManager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val audio: AudioManager? = context.getSystemService(AudioManager::class.java)
    private val proximity: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val light: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
    private val pocket: Sensor? = sensorManager?.getSensorList(Sensor.TYPE_ALL)?.firstOrNull { it.stringType.contains("pocket", ignoreCase = true) }
    private val stationary: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_STATIONARY_DETECT)
    private val motion: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_MOTION_DETECT)

    /** Where each context column comes from (sidecar `contextSources`); columns without a source stay empty. */
    fun sources(): Map<String, String> = buildMap {
        put("screen_unlocked", "core.device.screen")
        put("screen_on_ms", "core.device.screen")
        put("charging", "core.device.charging")
        if (audio != null) put("media_active", "AudioManager.isMusicActive (polled every 1 s)")
        proximity?.let { put("proximity_cm", "${it.name} (max ${it.maximumRange} cm)") }
        light?.let { put("light_lux", it.name) }
        pocket?.let { put("vendor_pocket", "${it.name} [${it.stringType}] — reference only") }
        if (stationary != null && motion != null) put("hw_stationary", "${stationary.name} / ${motion.name} — reference only")
    }

    /** `Settings.System.SCREEN_OFF_TIMEOUT` (readable without a permission); null if unavailable. */
    fun screenOffTimeoutMs(): Long? = runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT).toLong() }.getOrNull()

    /** Feeds [timeline] until the returned job is cancelled. */
    fun start(timeline: ContextTimeline, hub: DataReader, scope: CoroutineScope): Job = scope.launch {
        val manager = sensorManager
        val thread = HandlerThread("context-signals").apply { start() }
        val handler = Handler(thread.looper)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val at = epochOf(event.timestamp)
                when (event.sensor) {
                    proximity -> timeline.set(ContextSignal.PROXIMITY, at, event.values[0])
                    light -> timeline.set(ContextSignal.LIGHT, at, event.values[0])
                    pocket -> timeline.set(ContextSignal.VENDOR_POCKET, at, event.values[0])
                }
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        lateinit var onMotion: TriggerEventListener
        val onStationary = object : TriggerEventListener() {
            override fun onTrigger(event: TriggerEvent) {
                timeline.set(ContextSignal.HW_STATIONARY, epochOf(event.timestamp), true)
                motion?.let { manager?.requestTriggerSensor(onMotion, it) }
            }
        }
        onMotion = object : TriggerEventListener() {
            override fun onTrigger(event: TriggerEvent) {
                timeline.set(ContextSignal.HW_STATIONARY, epochOf(event.timestamp), false)
                stationary?.let { manager?.requestTriggerSensor(onStationary, it) }
            }
        }
        if (manager != null) {
            listOfNotNull(proximity, light, pocket).forEach { sensor ->
                if (!manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler)) {
                    logger.warn(TAG, "Context sensor not available: ${sensor.name}")
                }
            }
            if (stationary != null && motion != null) manager.requestTriggerSensor(onStationary, stationary)
        }
        launch {
            hub.state(CoreIds.SCREEN).collect { s ->
                timeline.setScreen(s.since ?: clock.now(), s.value?.let { v -> runCatching { ScreenState.valueOf(v) }.getOrNull() })
            }
        }
        launch {
            hub.state(CoreIds.CHARGING).collect { s -> timeline.set(ContextSignal.CHARGING, s.since ?: clock.now(), s.value?.let { it != "UNPLUGGED" }) }
        }
        if (audio != null) {
            launch {
                while (isActive) {
                    timeline.set(ContextSignal.MEDIA, clock.now(), audio.isMusicActive)
                    wallTime.sleep(1.seconds)
                }
            }
        }
        logger.info(TAG, "Context signals: ${sources().keys}")
        try {
            awaitCancellation()
        } finally {
            manager?.unregisterListener(listener)
            stationary?.let { manager?.cancelTriggerSensor(onStationary, it) }
            motion?.let { manager?.cancelTriggerSensor(onMotion, it) }
            thread.quitSafely()
        }
    }

    /** Converts a sensor timestamp (ns since boot) to epoch ms on the injected clock. */
    private fun epochOf(eventNanos: Long): Long = clock.now() - (BootClock.elapsedRealtimeNanos() - eventNanos) / 1_000_000

    private companion object {
        const val TAG = "recording"
    }
}
