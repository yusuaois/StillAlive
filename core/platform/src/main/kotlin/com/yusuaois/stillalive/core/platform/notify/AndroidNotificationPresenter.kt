package com.yusuaois.stillalive.core.platform.notify

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.notify.DeliveryResult
import com.yusuaois.stillalive.core.notify.NotificationPresenter
import com.yusuaois.stillalive.core.notify.PresentedNotification
import com.yusuaois.stillalive.core.platform.R
import com.yusuaois.stillalive.core.platform.locale.AppLocales
import com.yusuaois.stillalive.core.pluginapi.CoreChannels
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory

/**
 * Posts the ReminderEngine's notifications; apart from the sensing service, nothing else talks to the notification
 * manager. Buttons and the swipe-away are broadcasts to [ReminderActionReceiver] carrying realm, reminder and action.
 */
class AndroidNotificationPresenter(private val context: Context, private val logger: Logger) : NotificationPresenter {

    private val manager = NotificationManagerCompat.from(context)

    /** The app-level notification switch; also feeds the permission manager. */
    fun notificationsEnabled(): Boolean = manager.areNotificationsEnabled()

    @Volatile private var channelCategories: List<ReminderCategory> = emptyList()
    @Volatile private var channelLanguage: String? = null

    override suspend fun ensureChannels(categories: List<ReminderCategory>) {
        val language = language()
        val core = CORE_CHANNELS.map { (id, spec) -> channel(id, spec.first.resolve(language), spec.second) }
        val plugins = categories.filter { it.channel !in CORE_CHANNELS }.distinctBy { it.channel }
            .map { channel(it.channel, it.name.resolve(language), importanceOf(it.defaultPriority), it.description.resolve(language)) }
        manager.createNotificationChannelsCompat(core + plugins)
        channelCategories = categories
        channelLanguage = language
    }

    /** Re-creates the channels if the app language changed since [ensureChannels], so their names follow it. */
    suspend fun relocalizeChannels() {
        if (channelLanguage != null && channelLanguage != language()) ensureChannels(channelCategories)
    }

    override suspend fun show(notification: PresentedNotification): DeliveryResult {
        relocalizeChannels()
        if (!manager.areNotificationsEnabled()) return DeliveryResult.Blocked("notifications_disabled")
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return DeliveryResult.Blocked("permission_denied")
        }
        val existing = manager.getNotificationChannelCompat(notification.channel)
        if (existing == null) {
            manager.createNotificationChannel(channel(notification.channel, notification.channel, NotificationManagerCompat.IMPORTANCE_DEFAULT))
        } else if (existing.importance == NotificationManagerCompat.IMPORTANCE_NONE) {
            return DeliveryResult.Blocked("channel_disabled")
        }
        val language = language()
        val body = notification.body.resolve(language)
        val builder = NotificationCompat.Builder(context, notification.channel)
            .setSmallIcon(R.drawable.ic_stat_stillalive)
            .setContentTitle(notification.title.resolve(language))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSubText(notification.subText?.resolve(language))
            .setPriority(if (notification.priority >= Priority.HIGH) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(openApp())
            .setDeleteIntent(actionIntent(notification, notification.reminderIds.first(), actionId = null))
        notification.actions.forEach { action ->
            builder.addAction(0, action.label.resolve(language), actionIntent(notification, action.reminderId, action.actionId))
        }
        if (notification.fullScreen) {
            builder.setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true)
                // Own group: in the system's automatic app group the alarm would be silent and launch no full-screen intent.
                .setGroup(ALARM_GROUP)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setVibrate(longArrayOf(0, 800, 400, 800, 400, 800))
            if (canUseFullScreenIntent(context)) builder.setFullScreenIntent(fullScreenIntent(notification, language), true)
        }
        return try {
            // SystemUI launches a full-screen intent only for a new notification, so cancel the shown one first.
            if (notification.fullScreen) manager.cancel(notification.notificationId)
            manager.notify(notification.notificationId, builder.build())
            DeliveryResult.Shown
        } catch (e: SecurityException) {
            logger.warn(TAG, "notify() was refused", e)
            DeliveryResult.Blocked("permission_denied")
        }
    }

    override suspend fun cancel(notificationId: Int) = manager.cancel(notificationId)

    private fun actionIntent(n: PresentedNotification, reminderId: String, actionId: String?): PendingIntent {
        val intent = Intent(context, ReminderActionReceiver::class.java)
            .setAction(if (actionId == null) ReminderActionReceiver.ACTION_DISMISS else ReminderActionReceiver.ACTION_INVOKE)
            .putExtra(ReminderActionReceiver.EXTRA_REMINDER_ID, reminderId)
            .putExtra(ReminderActionReceiver.EXTRA_ACTION_ID, actionId)
            .putExtra(ReminderActionReceiver.EXTRA_REALM, n.realm)
            .putExtra(ReminderActionReceiver.EXTRA_NOTIFICATION_ID, n.notificationId)
        val requestCode = 31 * (31 * n.notificationId + reminderId.hashCode()) + (actionId?.hashCode() ?: 0)
        return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun fullScreenIntent(n: PresentedNotification, language: String): PendingIntent {
        val ok = n.actions.firstOrNull()
        val intent = Intent(context, SafetyAlertActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(SafetyAlertActivity.EXTRA_TITLE, n.title.resolve(language))
            .putExtra(SafetyAlertActivity.EXTRA_BODY, n.body.resolve(language))
            .putExtra(SafetyAlertActivity.EXTRA_BUTTON, ok?.label?.resolve(language))
            .putExtra(ReminderActionReceiver.EXTRA_REMINDER_ID, ok?.reminderId ?: n.reminderIds.first())
            .putExtra(ReminderActionReceiver.EXTRA_ACTION_ID, ok?.actionId)
            .putExtra(ReminderActionReceiver.EXTRA_REALM, n.realm)
            .putExtra(ReminderActionReceiver.EXTRA_NOTIFICATION_ID, n.notificationId)
        return PendingIntent.getActivity(context, n.notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun openApp(): PendingIntent? = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
        PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun language(): String = AppLocales.languageTag

    private fun channel(id: String, name: String, importance: Int, description: String? = null) =
        NotificationChannelCompat.Builder(id, importance).setName(name).setDescription(description).build()

    private fun importanceOf(priority: Priority) = when (priority) {
        Priority.LOW -> NotificationManagerCompat.IMPORTANCE_LOW
        Priority.NORMAL -> NotificationManagerCompat.IMPORTANCE_DEFAULT
        Priority.HIGH, Priority.CRITICAL -> NotificationManagerCompat.IMPORTANCE_HIGH
    }

    companion object {
        private const val TAG = "presenter"
        private const val ALARM_GROUP = "com.yusuaois.stillalive.safety.alarm"

        /** Android 14+ grants full-screen alerts only to alarm and calling apps by default; the user can allow it. */
        fun canUseFullScreenIntent(context: Context): Boolean =
            Build.VERSION.SDK_INT < 34 || context.getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent()

        val CORE_CHANNELS: Map<String, Pair<LocalizedText, Int>> = mapOf(
            CoreChannels.SERVICE to (LocalizedText.of("Sensing status", "Erfassungsstatus", "检测状态") to NotificationManagerCompat.IMPORTANCE_LOW),
            CoreChannels.SAFETY to (LocalizedText.of("Safety check", "Sicherheitsabfrage", "安全确认") to NotificationManagerCompat.IMPORTANCE_HIGH),
            CoreChannels.SCRIPT to (LocalizedText.of("Script reminders", "Skript-Erinnerungen", "脚本提醒") to NotificationManagerCompat.IMPORTANCE_DEFAULT),
            CoreChannels.DEBUG to (LocalizedText.of("Test notifications", "Testbenachrichtigungen", "测试通知") to NotificationManagerCompat.IMPORTANCE_DEFAULT),
        )
    }
}
