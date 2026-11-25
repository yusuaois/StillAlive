package com.yusuaois.stillalive

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.permissions.PermissionManager
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.platform.locale.AppLocales
import com.yusuaois.stillalive.core.platform.service.SensingService
import com.yusuaois.stillalive.core.runtime.CoreIds
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.ui.theme.StillAliveTheme
import com.yusuaois.stillalive.demo.DemoLaunch
import com.yusuaois.stillalive.di.ApplicationScope
import com.yusuaois.stillalive.navigation.StillAliveRoot
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var permissions: PermissionManager
    @Inject lateinit var appState: AppState
    @Inject lateinit var controller: RuntimeController
    @Inject lateinit var logger: Logger
    @Inject lateinit var demoLaunch: DemoLaunch

    @Inject
    @ApplicationScope
    lateinit var appScope: CoroutineScope

    private var lastInteraction: Long? = null

    /** Applies the UI language: the app's own choice or a supported system language, else English. */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocales.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) demoLaunch.handle(intent)
        val startWithOnboarding = !appState.onboardingDone.value
        setContent {
            StillAliveTheme {
                StillAliveRoot(startWithOnboarding = startWithOnboarding)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        demoLaunch.handle(intent)
    }

    override fun onResume() {
        super.onResume()
        permissions.refresh()
        if (appState.sensingEnabled.value) SensingService.start(this, logger)
        recordInteraction()
    }

    /** Appends a `core.app.interaction` liveness event: at most one per 5 min, LIVE realm only. */
    private fun recordInteraction() {
        val kind = if (lastInteraction == null) "OPENED" else "RESUMED"
        appScope.launch {
            val session = controller.awaitRunning()
            if (session.realm != Realm.LIVE) return@launch
            val now = session.clock.now()
            val last = lastInteraction
            if (last != null && now - last < INTERACTION_GAP_MS) return@launch
            lastInteraction = now
            session.hub.appendEvent(Event(type = CoreIds.APP_INTERACTION, at = now, source = PluginId.CORE, payload = buildJsonObject { put("kind", kind) }))
        }
    }

    private companion object {
        const val INTERACTION_GAP_MS = 5 * 60_000L
    }
}
