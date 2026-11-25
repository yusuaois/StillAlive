package com.yusuaois.stillalive.core.testing

import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.notify.DeliveryResult
import com.yusuaois.stillalive.core.notify.NotificationPresenter
import com.yusuaois.stillalive.core.notify.PresentedNotification
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import java.util.Collections

/**
 * Records what would have been posted to Android; [visible] holds the notifications currently on screen and a
 * non-null [blockedReason] simulates disabled notifications.
 */
class FakeNotificationPresenter : NotificationPresenter {
    val shown: MutableList<PresentedNotification> = Collections.synchronizedList(mutableListOf())
    val cancelled: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    val channels: MutableList<ReminderCategory> = Collections.synchronizedList(mutableListOf())
    private val onScreen = LinkedHashMap<Int, PresentedNotification>()

    @Volatile
    var blockedReason: String? = null

    val visible: List<PresentedNotification> get() = synchronized(onScreen) { onScreen.values.toList() }

    override suspend fun show(notification: PresentedNotification): DeliveryResult {
        blockedReason?.let { return DeliveryResult.Blocked(it) }
        shown += notification
        synchronized(onScreen) { onScreen[notification.notificationId] = notification }
        return DeliveryResult.Shown
    }

    override suspend fun cancel(notificationId: Int) {
        cancelled += notificationId
        synchronized(onScreen) { onScreen.remove(notificationId) }
    }

    override suspend fun ensureChannels(categories: List<ReminderCategory>) {
        channels += categories
    }
}

/** Keeps log lines for assertions. */
class RecordingLogger : Logger {
    val lines: MutableList<String> = Collections.synchronizedList(mutableListOf())
    override fun debug(tag: String, message: String) { lines += "D/$tag: $message" }
    override fun info(tag: String, message: String) { lines += "I/$tag: $message" }
    override fun warn(tag: String, message: String, error: Throwable?) { lines += "W/$tag: $message ${error ?: ""}".trimEnd() }
    override fun error(tag: String, message: String, error: Throwable?) { lines += "E/$tag: $message ${error ?: ""}".trimEnd() }
}
