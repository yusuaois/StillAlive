package com.yusuaois.stillalive.core.platform.service

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.platform.R
import com.yusuaois.stillalive.core.platform.locale.AppLocales
import com.yusuaois.stillalive.core.pluginapi.CoreChannels
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the sensing service's ongoing notification shows: replay, posture, recording or protocol step. */
data class ServiceStatus(
    val replay: ReplayStatus?,
    val posture: Posture,
    val postureSince: Long,
    val sensing: Boolean,
    val recordingSince: Long?,
    val now: Long,
    val zone: ZoneId,
    val protocol: ProtocolStatus? = null,
) {
    data class ProtocolStatus(val stepNumber: Int, val steps: Int, val title: String, val remainingMs: Long, val paused: Boolean)

    data class ReplayStatus(val scenario: String, val virtualNow: Long, val speed: Double, val progressPercent: Int, val playing: Boolean, val finished: Boolean)
}

/** Builds and updates the sensing service's ongoing notification on the `core.service` channel. */
class ServiceNotifications(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)
    private val time = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    private val timeWithSeconds = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

    fun ensureChannel() {
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CoreChannels.SERVICE, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(res.getString(R.string.channel_service)).setShowBadge(false).build(),
        )
    }

    private val res: Context get() = AppLocales.localized(context)

    fun build(status: ServiceStatus?): Notification {
        ensureChannel()
        val builder = NotificationCompat.Builder(context, CoreChannels.SERVICE)
            .setSmallIcon(R.drawable.ic_stat_stillalive)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp())
            .addAction(0, res.getString(R.string.service_stop), stopIntent())
        if (status == null) {
            return builder.setContentTitle(res.getString(R.string.service_starting)).build()
        }
        val replay = status.replay
        if (replay != null) {
            val clock = Instant.ofEpochMilli(replay.virtualNow).atZone(status.zone).format(timeWithSeconds)
            val line = when {
                replay.finished -> res.getString(R.string.service_replay_finished)
                !replay.playing -> res.getString(R.string.service_replay_paused, clock)
                else -> res.getString(R.string.service_replay_line, clock, replay.speed.toInt(), replay.progressPercent)
            }
            builder.setContentTitle(res.getString(R.string.service_replay_title, replay.scenario))
                .setContentText(line)
                .setSubText(res.getString(R.string.service_demo_data))
        } else {
            val title = if (status.recordingSince != null) res.getString(R.string.service_recording_title) else res.getString(R.string.service_live_title)
            val protocol = status.protocol
            val text = when {
                protocol != null && protocol.paused -> res.getString(R.string.service_protocol_paused, protocol.stepNumber, protocol.steps, protocol.title)
                protocol != null -> res.getString(
                    R.string.service_protocol_line, protocol.stepNumber, protocol.steps, protocol.title,
                    String.format(Locale.ROOT, "%d:%02d", protocol.remainingMs / 60_000, protocol.remainingMs / 1000 % 60),
                )
                !status.sensing -> res.getString(R.string.service_waiting_for_data)
                else -> res.getString(R.string.service_posture_line, postureLabel(status.posture), Instant.ofEpochMilli(status.postureSince).atZone(status.zone).format(time))
            }
            builder.setContentTitle(title).setContentText(text)
            status.recordingSince?.let { builder.setWhen(it).setUsesChronometer(true).setShowWhen(true) }
        }
        return builder.build()
    }

    fun update(notificationId: Int, status: ServiceStatus) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        manager.notify(notificationId, build(status))
    }

    private fun postureLabel(posture: Posture): String = res.getString(
        when (posture) {
            Posture.SEDENTARY -> R.string.posture_sedentary
            Posture.STANDING -> R.string.posture_standing
            Posture.ACTIVE -> R.string.posture_active
            Posture.UNKNOWN, Posture.NOT_CARRIED -> R.string.posture_unknown
        },
    )

    private fun openApp(): PendingIntent? = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
        PendingIntent.getActivity(context, 1, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun stopIntent(): PendingIntent = PendingIntent.getService(
        context, 2, Intent(context, SensingService::class.java).setAction(SensingService.ACTION_STOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
