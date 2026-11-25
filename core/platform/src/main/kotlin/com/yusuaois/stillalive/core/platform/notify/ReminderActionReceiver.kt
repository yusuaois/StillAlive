package com.yusuaois.stillalive.core.platform.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.common.time.within
import com.yusuaois.stillalive.core.runtime.RuntimeController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

/**
 * Receives notification buttons and the swipe-away and forwards them to the current session's ReminderEngine.
 * A notification from a realm that is no longer active is only removed.
 */
@AndroidEntryPoint
class ReminderActionReceiver : BroadcastReceiver() {

    @Inject lateinit var controller: RuntimeController
    @Inject lateinit var presenter: AndroidNotificationPresenter
    @Inject lateinit var wallTime: WallTimeSource
    @Inject lateinit var logger: Logger

    override fun onReceive(context: Context, intent: Intent) {
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID) ?: return
        val actionId = intent.getStringExtra(EXTRA_ACTION_ID)
        val realm = intent.getStringExtra(EXTRA_REALM)
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                val session = wallTime.within(8.seconds) { controller.awaitRunning() }
                val handled = session != null && session.realm.name == realm && session.engine.onUserAction(reminderId, actionId)
                if (!handled) {
                    logger.info(TAG, "Stale notification action ($realm, $reminderId, $actionId): removing it")
                    if (notificationId >= 0) presenter.cancel(notificationId)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "reminder-action"
        const val ACTION_INVOKE = "com.yusuaois.stillalive.action.REMINDER_ACTION"
        const val ACTION_DISMISS = "com.yusuaois.stillalive.action.REMINDER_DISMISS"
        const val EXTRA_REMINDER_ID = "reminderId"
        const val EXTRA_ACTION_ID = "actionId"
        const val EXTRA_REALM = "realm"
        const val EXTRA_NOTIFICATION_ID = "notificationId"
    }
}
