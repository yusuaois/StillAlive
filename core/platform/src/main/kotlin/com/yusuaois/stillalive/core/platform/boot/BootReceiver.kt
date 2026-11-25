package com.yusuaois.stillalive.core.platform.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.platform.service.SensingService
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Restarts live sensing after a reboot or an app update if it was switched on before; the `health` foreground
 * service type may be started from BOOT_COMPLETED. OEM auto-start managers may still block it.
 */
@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    @Inject lateinit var appState: AppState
    @Inject lateinit var logger: Logger

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!appState.sensingEnabled.value) return
        val started = SensingService.start(context, logger)
        logger.info("boot", "${intent.action}: sensing service ${if (started) "started" else "could not be started"}")
    }
}
