package com.yusuaois.stillalive.core.platform.notify

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.common.NoOpLogger
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.notify.DeliveryResult
import com.yusuaois.stillalive.core.notify.PresentedAction
import com.yusuaois.stillalive.core.notify.PresentedNotification
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidNotificationPresenterTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val presenter = AndroidNotificationPresenter(context, NoOpLogger)
    private val manager = context.getSystemService(NotificationManager::class.java)

    private val sitting = ReminderCategory("sedentary.break", LocalizedText.of("Sitting breaks", "Sitzpausen", "久坐休息"), LocalizedText.verbatim("After long sitting"))

    private fun notification(channel: String = "sedentary.break") = PresentedNotification(
        notificationId = 42, channel = channel, priority = Priority.NORMAL,
        title = LocalizedText.of("Time to stand up", "Zeit aufzustehen", "该站起来了"), body = LocalizedText.verbatim("45 min sitting"),
        actions = listOf(PresentedAction("r1", "snooze", LocalizedText.of("Later", "Später", "稍后"))),
        reminderIds = listOf("r1"), realm = "REPLAY", subText = LocalizedText.verbatim("Demo data"),
    )

    @Test
    fun `channels, content, buttons and the swipe-away reach the action receiver`() = runTest {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        presenter.ensureChannels(listOf(sitting))
        assertThat(manager.notificationChannels.map { it.id }).containsAtLeast("core.service", "core.safety", "core.script", "core.debug", "sedentary.break")
        assertThat(manager.getNotificationChannel("core.service").importance).isEqualTo(NotificationManager.IMPORTANCE_LOW)

        assertThat(presenter.show(notification())).isEqualTo(DeliveryResult.Shown)
        val posted = shadowOf(manager).getNotification(42)
        assertThat(posted.channelId).isEqualTo("sedentary.break")
        assertThat(posted.extras.getString(Notification.EXTRA_TITLE)).isEqualTo("Time to stand up")
        assertThat(posted.extras.getString(Notification.EXTRA_SUB_TEXT)).isEqualTo("Demo data")
        assertThat(posted.actions).hasLength(1)
        val button = shadowOf(posted.actions[0].actionIntent).savedIntent
        assertThat(button.action).isEqualTo(ReminderActionReceiver.ACTION_INVOKE)
        assertThat(button.getStringExtra(ReminderActionReceiver.EXTRA_REMINDER_ID)).isEqualTo("r1")
        assertThat(button.getStringExtra(ReminderActionReceiver.EXTRA_ACTION_ID)).isEqualTo("snooze")
        assertThat(button.getStringExtra(ReminderActionReceiver.EXTRA_REALM)).isEqualTo("REPLAY")
        val swipe = shadowOf(posted.deleteIntent).savedIntent
        assertThat(swipe.action).isEqualTo(ReminderActionReceiver.ACTION_DISMISS)
        assertThat(swipe.getStringExtra(ReminderActionReceiver.EXTRA_ACTION_ID)).isNull()

        presenter.cancel(42)
        assertThat(shadowOf(manager).getNotification(42)).isNull()
    }

    @Test
    fun `the safety alarm replaces the question in its own alerting group`() = runTest {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        presenter.ensureChannels(emptyList())
        val question = notification(channel = "core.safety").copy(
            notificationId = 7, priority = Priority.CRITICAL, title = LocalizedText.verbatim("Are you OK?"),
            actions = listOf(PresentedAction("r1", "ok", LocalizedText.verbatim("I'm OK"))),
        )
        presenter.show(question)
        assertThat(shadowOf(manager).getNotification(7).fullScreenIntent).isNull()

        assertThat(presenter.show(question.copy(fullScreen = true))).isEqualTo(DeliveryResult.Shown)
        val alarm = shadowOf(manager).getNotification(7)
        assertThat(alarm.category).isEqualTo(Notification.CATEGORY_ALARM)
        assertThat(alarm.group).isEqualTo("com.yusuaois.stillalive.safety.alarm")
        assertThat(alarm.groupAlertBehavior).isEqualTo(Notification.GROUP_ALERT_CHILDREN)
        if (AndroidNotificationPresenter.canUseFullScreenIntent(context)) {
            val fullScreen = shadowOf(alarm.fullScreenIntent).savedIntent
            assertThat(fullScreen.component?.className).isEqualTo(SafetyAlertActivity::class.java.name)
            assertThat(fullScreen.getStringExtra(ReminderActionReceiver.EXTRA_ACTION_ID)).isEqualTo("ok")
        } else {
            assertThat(alarm.fullScreenIntent).isNull()
        }
        assertThat(shadowOf(manager).allNotifications).hasSize(1)
    }

    @Test
    fun `missing permission, switched-off notifications and a disabled channel are reported as blocked`() = runTest {
        presenter.ensureChannels(listOf(sitting))
        assertThat(presenter.show(notification())).isEqualTo(DeliveryResult.Blocked("permission_denied"))

        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager.createNotificationChannel(NotificationChannel("hydration.drink", "Drink", NotificationManager.IMPORTANCE_NONE))
        assertThat(presenter.show(notification(channel = "hydration.drink"))).isEqualTo(DeliveryResult.Blocked("channel_disabled"))

        shadowOf(manager).setNotificationsEnabled(false)
        assertThat(presenter.notificationsEnabled()).isFalse()
        assertThat(presenter.show(notification())).isEqualTo(DeliveryResult.Blocked("notifications_disabled"))
        assertThat(shadowOf(manager).allNotifications).isEmpty()
    }
}
