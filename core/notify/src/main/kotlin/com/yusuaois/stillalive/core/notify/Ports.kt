package com.yusuaois.stillalive.core.notify

import com.yusuaois.stillalive.core.model.data.DndWindow
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import com.yusuaois.stillalive.core.pluginapi.ReminderRequest
import kotlinx.serialization.Serializable

/** Global reminder policy settings (defaults in `CoreDefaults`); CRITICAL reminders pass through the [dnd] windows. */
data class ReminderPolicySettings(
    val dnd: List<DndWindow>,
    val minGapMs: Long,
    val perCategoryPerHour: Int,
    val mergeWindowMs: Long,
)

/**
 * One Android notification as the engine wants it shown; posted by `:core:platform`. [fullScreen] marks an
 * escalation step: a full-screen alert with sound, or a loud heads-up without the permission.
 */
data class PresentedNotification(
    val notificationId: Int,
    val channel: String,
    val priority: Priority,
    val title: LocalizedText,
    val body: LocalizedText,
    val actions: List<PresentedAction>,
    val reminderIds: List<String>,
    val realm: String,
    val subText: LocalizedText? = null,
    val fullScreen: Boolean = false,
)

data class PresentedAction(val reminderId: String, val actionId: String, val label: LocalizedText)

sealed interface DeliveryResult {
    data object Shown : DeliveryResult
    data class Blocked(val reason: String) : DeliveryResult
}

/** Port that shows notifications; the Android implementation in `:core:platform` is the only one that posts them. */
interface NotificationPresenter {
    suspend fun show(notification: PresentedNotification): DeliveryResult
    suspend fun cancel(notificationId: Int)
    suspend fun ensureChannels(categories: List<ReminderCategory>)
}

/** Port: inexact fallback wake-up when the process may die (LIVE: WorkManager; REPLAY: no-op). */
fun interface WakeupScheduler {
    fun scheduleFallbackWakeup(atEpochMs: Long?)
}

object NoWakeup : WakeupScheduler {
    override fun scheduleFallbackWakeup(atEpochMs: Long?) = Unit
}

/**
 * A reminder the engine still tracks (pending, or shown and not yet terminal). Staleness is measured from
 * [requestedAt]; [escalated] counts the escalation steps already carried out.
 */
@Serializable
data class PersistedReminder(
    val id: String,
    val plugin: PluginId,
    val request: ReminderRequest,
    val requestedAt: Long,
    val dueAt: Long,
    val shownAt: Long? = null,
    val notificationId: Int? = null,
    val visible: Boolean = false,
    val escalated: Int = 0,
)

/** Port: pending and shown reminders of a realm survive process death (LIVE: Room; REPLAY: memory). */
interface PendingReminderStore {
    suspend fun loadAll(): List<PersistedReminder>
    suspend fun put(reminder: PersistedReminder)
    suspend fun remove(id: String)
}

class InMemoryPendingReminderStore : PendingReminderStore {
    private val map = LinkedHashMap<String, PersistedReminder>()
    override suspend fun loadAll(): List<PersistedReminder> = synchronized(map) { map.values.toList() }
    override suspend fun put(reminder: PersistedReminder) { synchronized(map) { map[reminder.id] = reminder } }
    override suspend fun remove(id: String) { synchronized(map) { map.remove(id) } }
}

/**
 * Lets a session swap the presenter at run time: while replay history is simulated a simulated user receives the
 * reminders; when today's replay begins the Android presenter takes over.
 */
class SwitchablePresenter(initial: NotificationPresenter) : NotificationPresenter {
    @Volatile
    var target: NotificationPresenter = initial
        private set

    fun switchTo(presenter: NotificationPresenter) {
        target = presenter
    }

    override suspend fun show(notification: PresentedNotification): DeliveryResult = target.show(notification)
    override suspend fun cancel(notificationId: Int) = target.cancel(notificationId)
    override suspend fun ensureChannels(categories: List<ReminderCategory>) = target.ensureChannels(categories)
}
