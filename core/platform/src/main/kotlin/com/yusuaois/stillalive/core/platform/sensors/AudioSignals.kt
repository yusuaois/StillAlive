package com.yusuaois.stillalive.core.platform.sensors

import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import androidx.annotation.RequiresApi
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.sensing.source.SensorBatch
import com.yusuaois.stillalive.core.sensing.source.SensorChannel
import java.util.concurrent.Executor

/**
 * Call, media and headset state from the [AudioManager] without runtime permissions (audio mode, playback
 * configurations, output devices). Every callback runs on [handler], so the fields need no locking.
 */
internal class AudioSignals(
    private val audio: AudioManager,
    private val handler: Handler,
    private val clock: Clock,
    private val emit: (SensorBatch.DeviceState) -> Unit,
) {
    private var call: String? = null
    private var media: String? = null
    private var headset: String? = null
    private var pendingStop: Runnable? = null
    private var modeListener: Any? = null

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) = onPlayback(playing(configs))
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = reportHeadset()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = reportHeadset()
    }

    private val pollMode = object : Runnable {
        override fun run() {
            reportCall()
            handler.postDelayed(this, MODE_POLL_MS)
        }
    }

    fun start() = handler.post {
        reportCall()
        onPlayback(playing(audio.activePlaybackConfigurations))
        reportHeadset()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) addModeListener() else handler.postDelayed(pollMode, MODE_POLL_MS)
        audio.registerAudioPlaybackCallback(playbackCallback, handler)
        audio.registerAudioDeviceCallback(deviceCallback, handler)
    }

    fun stop() {
        audio.unregisterAudioPlaybackCallback(playbackCallback)
        audio.unregisterAudioDeviceCallback(deviceCallback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) removeModeListener()
        handler.removeCallbacks(pollMode)
        pendingStop?.let(handler::removeCallbacks)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun addModeListener() {
        val listener = AudioManager.OnModeChangedListener { reportCall() }
        audio.addOnModeChangedListener(Executor { handler.post(it) }, listener)
        modeListener = listener
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun removeModeListener() {
        (modeListener as? AudioManager.OnModeChangedListener)?.let(audio::removeOnModeChangedListener)
    }

    private fun reportCall() {
        val value = when (audio.mode) {
            AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION -> "IN_CALL"
            AudioManager.MODE_RINGTONE -> "RINGING"
            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && audio.mode in REDIRECT_MODES) "IN_CALL" else "IDLE"
        }
        if (value == call) return
        call = value
        emit(SensorBatch.DeviceState(SensorChannel.CALL, clock.now(), value))
    }

    /**
     * Reports playback start at once and a stop only after [STOP_DELAY_MS] without playback, so that a player moving
     * to the next track is no change.
     */
    private fun onPlayback(playing: Boolean) {
        if (playing) {
            pendingStop?.let(handler::removeCallbacks)
            pendingStop = null
            if (media != PLAYING) report(PLAYING, clock.now())
        } else if (media == null) {
            report(STOPPED, clock.now())
        } else if (media == PLAYING && pendingStop == null) {
            val stoppedAt = clock.now()
            val r = Runnable {
                pendingStop = null
                report(STOPPED, stoppedAt)
            }
            pendingStop = r
            handler.postDelayed(r, STOP_DELAY_MS)
        }
    }

    private fun report(value: String, at: Long) {
        media = value
        emit(SensorBatch.DeviceState(SensorChannel.MEDIA, at, value))
    }

    private fun playing(configs: List<AudioPlaybackConfiguration>): Boolean =
        configs.any { it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA || it.audioAttributes.usage == AudioAttributes.USAGE_GAME }

    private fun reportHeadset() {
        val value = if (audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in headsetTypes }) "CONNECTED" else "NONE"
        if (value == headset) return
        headset = value
        emit(SensorBatch.DeviceState(SensorChannel.HEADSET, clock.now(), value))
    }

    private companion object {
        const val PLAYING = "PLAYING"
        const val STOPPED = "STOPPED"
        const val MODE_POLL_MS = 15_000L
        const val STOP_DELAY_MS = 5_000L

        /** MODE_CALL_REDIRECT (5) and MODE_COMMUNICATION_REDIRECT (6), API 33; MODE_CALL_SCREENING (4) is a screening app, not the person. */
        val REDIRECT_MODES = setOf(5, 6)

        val headsetBase = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_HEADSET,
        )

        /** Headsets, headphones and hearing aids; TYPE_HEARING_AID (23) from API 28, TYPE_BLE_HEADSET (26) from API 31. */
        val headsetTypes: Set<Int> = headsetBase + buildSet {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) add(23)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(26)
        }
    }
}
