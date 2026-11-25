package com.yusuaois.stillalive.demo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Receives `pause`, `resume`, `seek` and `live` demo commands as a broadcast, so the app is not brought to the front
 * over the safety check's full-screen alarm. Debug manifest only; [DemoLaunch] ignores it in non-debuggable builds.
 */
@AndroidEntryPoint
class DemoCommandReceiver : BroadcastReceiver() {

    @Inject lateinit var demoLaunch: DemoLaunch

    override fun onReceive(context: Context, intent: Intent) {
        demoLaunch.handle(intent)
    }
}
