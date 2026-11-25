package com.yusuaois.stillalive.core.platform.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.platform.locale.AppLocales
import com.yusuaois.stillalive.core.platform.recording.RecordingManager
import com.yusuaois.stillalive.core.platform.sensors.AndroidSensorSource
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeSession
import com.yusuaois.stillalive.core.runtime.SessionState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

/**
 * Foreground service of type `health`: keeps the process alive while live sensing, a replay or a recording runs,
 * attaches the Android sensor source to the LIVE session and shows the ongoing status notification.
 */
@AndroidEntryPoint
class SensingService : Service() {

    @Inject lateinit var controller: RuntimeController
    @Inject lateinit var appState: AppState
    @Inject lateinit var source: AndroidSensorSource
    @Inject lateinit var recording: RecordingManager
    @Inject lateinit var notifications: ServiceNotifications
    @Inject lateinit var wallTime: WallTimeSource
    @Inject lateinit var logger: Logger

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var observing = false
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var cpuWanted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!enterForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            scope.launch { stopRequested() }
            return START_NOT_STICKY
        }
        if (!observing) {
            observing = true
            observe()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        holdCpu(false)
        super.onDestroy()
    }

    /**
     * Acquires or releases the partial wake lock; the motion sensors are non-wake-up, so with a suspended CPU their
     * FIFO overflows and samples are lost. Held across calls until released here or in [onDestroy].
     */
    @SuppressLint("WakelockTimeout", "Wakelock")
    @Synchronized
    private fun holdCpu(hold: Boolean) {
        cpuWanted = hold
        if (hold) {
            val lock = wakeLock ?: getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StillAlive:sensing")
                ?.also { it.setReferenceCounted(false); wakeLock = it }
            if (lock != null && !lock.isHeld) {
                lock.acquire()
                logger.info(TAG, "CPU wake lock acquired")
            }
        } else if (wakeLock?.isHeld == true) {
            wakeLock?.release()
            logger.info(TAG, "CPU wake lock released")
        }
    }

    /** Android 14+: the health type needs ACTIVITY_RECOGNITION; without it the service cannot run (no crash). */
    private fun enterForeground(): Boolean = try {
        val type = when {
            Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
            Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST
            else -> 0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notifications.build(null), type)
        true
    } catch (e: Exception) {
        logger.warn(TAG, "Cannot run as foreground service", e)
        false
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observe() {
        val recordingOn = recording.active.map { it != null }.distinctUntilChanged()
        val situation = controller.session.flatMapLatest { session ->
            if (session == null) {
                flowOf(null)
            } else {
                combine(session.state, appState.sensingEnabled, recordingOn) { state, enabled, rec -> Situation(session, state, enabled, rec) }
            }
        }
        scope.launch {
            situation.map { s -> s?.takeIf { it.state == SessionState.RUNNING && it.session.realm == Realm.LIVE && it.sensingEnabled }?.session }
                .distinctUntilChanged()
                .collectLatest { live ->
                    if (live == null) return@collectLatest
                    val job = live.attachSource(source)
                    try {
                        awaitCancellation()
                    } finally {
                        job.cancel()
                    }
                }
        }
        // A replay is paced by wall time, so it also needs the CPU awake while the screen is off.
        scope.launch {
            combine(situation, appState.cpuWakeLock) { s, wanted ->
                s != null && s.state == SessionState.RUNNING && when (s.session.realm) {
                    Realm.LIVE -> (s.sensingEnabled && wanted) || s.recording
                    Realm.REPLAY -> wanted
                }
            }.distinctUntilChanged().collect(::holdCpu)
        }
        scope.launch {
            situation.distinctUntilChanged().collect { s ->
                if (s == null || s.state != SessionState.RUNNING) return@collect
                val needed = (s.session.realm == Realm.LIVE && s.sensingEnabled) || s.session.realm == Realm.REPLAY || s.recording
                if (!needed) {
                    logger.info(TAG, "Nothing to do (live sensing off, no replay, no recording): stopping")
                    stopSelf()
                }
            }
        }
        scope.launch {
            var ticks = 0
            while (isActive) {
                controller.session.value?.let { notifications.update(NOTIFICATION_ID, status(it)) }
                if (++ticks % RENEW_EVERY_TICKS == 0) renewCpu()
                wallTime.sleep(1.seconds)
            }
        }
    }

    /**
     * Renews the wanted wake lock (release + acquire): some OEM builds drop an app's wake lock silently while `isHeld`
     * stays true, so a plain `acquire()` would do nothing.
     */
    @SuppressLint("WakelockTimeout", "Wakelock")
    @Synchronized
    private fun renewCpu() {
        if (!cpuWanted) return
        val lock = wakeLock ?: return
        if (lock.isHeld) lock.release()
        lock.acquire()
    }

    private data class Situation(val session: RuntimeSession, val state: SessionState, val sensingEnabled: Boolean, val recording: Boolean)

    private fun status(session: RuntimeSession): ServiceStatus {
        val posture = session.hub.posture().value
        val replay = session.replay?.let { run ->
            val s = run.driver.state.value
            ServiceStatus.ReplayStatus(run.scenario.name.resolve(AppLocales.languageTag), s.virtualNow, s.speed.factor, (s.progress * 100).toInt(), s.playing, s.finished)
        }
        val active = recording.active.value
        val now = session.clock.now()
        val protocol = active?.progress?.takeIf { !it.finished }?.let { p ->
            val step = active.protocol?.steps?.getOrNull(p.stepIndex)
            ServiceStatus.ProtocolStatus(
                stepNumber = p.stepIndex + 1, steps = active.protocol?.steps?.size ?: 0,
                title = step?.label?.resolve(AppLocales.languageTag) ?: "",
                remainingMs = p.phaseEnd?.let { (it - now).coerceAtLeast(0) } ?: p.remainingMs, paused = p.paused,
            )
        }
        return ServiceStatus(replay, posture.posture, posture.since, posture.sensing, active?.startedAt, now, session.clock.zone, protocol)
    }

    /** "Stop" in the notification: a replay goes back to live data, live sensing is switched off. */
    private suspend fun stopRequested() {
        val session = controller.session.value
        recording.stop()
        if (session?.realm == Realm.REPLAY) {
            controller.startLive()
            if (!appState.sensingEnabled.value) stopSelf()
        } else {
            appState.setSensingEnabled(false)
            stopSelf()
        }
    }

    companion object {
        private const val TAG = "sensing-service"
        const val NOTIFICATION_ID = 1
        /** Seconds between two renewals of the wake lock (the status loop ticks once per second). */
        private const val RENEW_EVERY_TICKS = 30
        const val ACTION_STOP = "com.yusuaois.stillalive.action.STOP_SENSING"

        /** Starts (or pokes) the service; false if Android does not allow it right now (background start). */
        fun start(context: Context, logger: Logger? = null): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, SensingService::class.java))
            true
        } catch (e: Exception) {
            logger?.warn(TAG, "Cannot start the sensing service now", e)
            false
        }
    }
}
