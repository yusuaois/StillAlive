package com.yusuaois.stillalive

import android.app.Application
import android.content.res.Configuration
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.database.ConfigStores
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.platform.diagnostics.LongRunTest
import com.yusuaois.stillalive.core.platform.locale.AppLocales
import com.yusuaois.stillalive.core.platform.notify.AndroidNotificationPresenter
import com.yusuaois.stillalive.core.platform.work.ScriptWakeup
import com.yusuaois.stillalive.core.platform.work.WorkManagerWakeupScheduler
import com.yusuaois.stillalive.core.runtime.DashboardService
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.di.ApplicationScope
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class StillAliveApplication : Application() {

    @Inject lateinit var controller: RuntimeController
    @Inject lateinit var config: ConfigStores
    @Inject lateinit var dashboard: DashboardService
    @Inject lateinit var logger: Logger
    @Inject lateinit var longRun: LongRunTest
    @Inject lateinit var presenter: AndroidNotificationPresenter
    @Inject lateinit var appState: AppState

    @Inject
    @ApplicationScope
    lateinit var appScope: CoroutineScope

    /**
     * Starts the LIVE session with the process, so notification actions and WorkManager wake-ups always find a running
     * engine. Configuration is read first, so a disabled plugin never starts.
     */
    override fun onCreate() {
        super.onCreate()
        AppLocales.refresh(this)
        appScope.launch {
            config.awaitReady()
            dashboard.ensureCoreWidgets()
            val session = controller.startLive()
            logger.info("app", "LIVE session ${session.id} started; plugins ${session.host.plugins.value.map { "${it.manifest.id.value}=${it.state}" }}")
            longRun.resume()
        }
        appScope.launch {
            combine(config.scripts.scripts.map { it.isNotEmpty() }, appState.sensingEnabled) { scripts, sensing -> scripts && sensing }
                .distinctUntilChanged()
                .collect { ScriptWakeup.update(this@StillAliveApplication, it) }
        }
        appScope.launch {
            appState.sensingEnabled.drop(1).collect { on ->
                if (!on) WorkManagerWakeupScheduler.cancel(this@StillAliveApplication)
            }
        }
        appScope.launch {
            AppLocales.locale.drop(1).collect { presenter.relocalizeChannels() }
        }
    }

    /** Re-reads the UI language after the system or per-app language changed, or the default locale was reset. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLocales.refresh(this)
    }
}
