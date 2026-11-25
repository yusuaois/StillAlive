package com.yusuaois.stillalive.demo

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.model.data.DndWindow
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.platform.service.SensingService
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.runtime.CoreDefaults
import com.yusuaois.stillalive.core.runtime.CoreSettings
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeEnvironment
import com.yusuaois.stillalive.core.sensing.replay.ReplaySpeed
import com.yusuaois.stillalive.di.ApplicationScope
import com.yusuaois.stillalive.feature.export.ExportManifest
import com.yusuaois.stillalive.feature.export.ExportSettings
import com.yusuaois.stillalive.feature.safety.SafetyIds
import com.yusuaois.stillalive.feature.safety.SafetyManifest
import com.yusuaois.stillalive.feature.safety.SafetySettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Handles the debug-only [ACTION] intent: `setup` applies the demo settings, `scenario` + `speed` (+ `history`, `date`)
 * starts a replay, `command` pauses, resumes, seeks (`to` = `HH:mm`), goes live or starts the safety check, and the
 * export extras set the export settings one by one. Release builds ignore it.
 */
@Singleton
class DemoLaunch @Inject constructor(
    private val env: RuntimeEnvironment,
    private val appState: AppState,
    private val controller: RuntimeController,
    private val demoReplays: DemoReplays,
    private val logger: Logger,
    @ApplicationContext private val context: Context,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    /** Handles a demo intent; false for any other intent (and for every intent in a release build). */
    fun handle(intent: Intent?): Boolean {
        if (intent?.action != ACTION) return false
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) {
            logger.warn(TAG, "Demo intent ignored: not a debug build")
            return false
        }
        val setup = intent.getBooleanExtra(EXTRA_SETUP, false)
        val scenario = intent.getStringExtra(EXTRA_SCENARIO)
        val speed = ReplaySpeed.entries.firstOrNull { it.factor.toInt() == intent.getIntExtra(EXTRA_SPEED, 60) } ?: ReplaySpeed.X60
        val history = intent.getIntExtra(EXTRA_HISTORY, -1)
        val command = intent.getStringExtra(EXTRA_COMMAND)
        val seekTo = intent.getStringExtra(EXTRA_TO)?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
        val stepMinutes = intent.getIntExtra(EXTRA_STEP_MINUTES, 1)
        val date = intent.getStringExtra(EXTRA_DATE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (setup) appState.setOnboardingDone(true)
        val export = exportExtras(intent)
        if (scenario != null) SensingService.start(context, logger)
        appScope.launch {
            if (setup) applyDemoSettings()
            export.forEach { (key, value) -> env.settingsStore.set(ExportManifest.ID, key, value) }
            if (history >= 0) env.settingsStore.set(PluginId.CORE, CoreSettings.DEMO_HISTORY_DAYS, JsonPrimitive(history))
            val driver = controller.session.value?.replay?.driver
            when (command) {
                "pause" -> driver?.pause()
                "resume" -> driver?.resume()
                "live" -> controller.startLive()
                "seek" -> controller.session.value?.replay?.let { replay ->
                    val zone = controller.session.value?.clock?.zone ?: return@let
                    val day = Instant.ofEpochMilli(replay.startEpochMs).atZone(zone).toLocalDate()
                    seekTo?.let { replay.driver.seekTo(day.atTime(it).atZone(zone).toInstant().toEpochMilli()) }
                }
                "safety-check" -> {
                    val args = buildJsonObject { put("stepMinutes", stepMinutes) }
                    val result = controller.session.value?.host?.invokeAction(SafetyManifest.ID, PluginAction(SafetyIds.ACTION_DEBUG_CHECK, args, ActionOrigin.DEBUG))
                    logger.info(TAG, "Demo: safety check now, $stepMinutes min per step: $result")
                }
            }
            if (scenario != null) {
                logger.info(TAG, "Demo: replay $scenario${date?.let { " on $it" } ?: ""} at ${speed.factor.toInt()}×")
                try {
                    demoReplays.start(scenario, speed, date)
                    logger.info(TAG, "Demo: replay $scenario running")
                } catch (e: Exception) {
                    logger.error(TAG, "Demo: replay $scenario could not start", e)
                }
                SensingService.start(context, logger)
            }
        }
        return true
    }

    /** Export settings from `exportHost`, `exportToken`, `exportDemoToken`, `department`, `bucket` and `export` (on/off). */
    private fun exportExtras(intent: Intent): List<Pair<String, JsonPrimitive>> = buildList {
        intent.getStringExtra(EXTRA_EXPORT_HOST)?.let { add(ExportSettings.BROKER_HOST to JsonPrimitive(it)) }
        intent.getStringExtra(EXTRA_EXPORT_TOKEN)?.let { add(ExportSettings.ACCESS_TOKEN to JsonPrimitive(it)) }
        intent.getStringExtra(EXTRA_EXPORT_DEMO_TOKEN)?.let { add(ExportSettings.DEMO_ACCESS_TOKEN to JsonPrimitive(it)) }
        intent.getStringExtra(EXTRA_DEPARTMENT)?.let { add(ExportSettings.DEPARTMENT to JsonPrimitive(it)) }
        intent.getStringExtra(EXTRA_BUCKET)?.let { add(ExportSettings.BUCKET to JsonPrimitive(it)) }
        if (intent.hasExtra(EXTRA_EXPORT)) add(ExportSettings.ENABLED to JsonPrimitive(intent.getBooleanExtra(EXTRA_EXPORT, false)))
    }

    private suspend fun applyDemoSettings() {
        val s = env.settingsStore
        val core = PluginId.CORE
        val windows = CoreDefaults.DND_WINDOWS + DndWindow("Focus time", "10:00", "11:30", listOf("WED")) + DndWindow("Meeting", "15:00", "16:00", listOf("TUE"))
        s.set(core, CoreSettings.DND_WINDOWS, JsonPrimitive(DndWindow.encode(windows)))
        val export = ExportManifest.ID
        s.set(export, ExportSettings.BROKER_HOST, JsonPrimitive("10.0.2.2"))
        s.set(export, ExportSettings.BROKER_PORT, JsonPrimitive(1883))
        s.set(export, ExportSettings.ACCESS_TOKEN, null)
        s.set(export, ExportSettings.DEMO_ACCESS_TOKEN, JsonPrimitive("stillalive-demo"))
        s.set(export, ExportSettings.DEPARTMENT, JsonPrimitive("Office"))
        s.set(export, ExportSettings.BUCKET, JsonPrimitive("1"))
        s.set(export, ExportSettings.ENABLED, JsonPrimitive(true))
        val safety = SafetyManifest.ID
        s.set(safety, SafetySettings.DEMO_MODE, JsonPrimitive(true))
        s.set(safety, SafetySettings.CONTACT_NAME, JsonPrimitive("Anna"))
        s.set(safety, SafetySettings.ALERT_PLATFORM, JsonPrimitive(true))
        s.set(safety, SafetySettings.ENABLED, JsonPrimitive(true))
        logger.info(TAG, "Demo settings applied")
    }

    companion object {
        const val ACTION = "com.yusuaois.stillalive.action.DEMO"
        const val EXTRA_SETUP = "setup"
        const val EXTRA_SCENARIO = "scenario"
        const val EXTRA_SPEED = "speed"
        const val EXTRA_HISTORY = "history"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_TO = "to"
        const val EXTRA_DATE = "date"
        const val EXTRA_STEP_MINUTES = "stepMinutes"
        const val EXTRA_EXPORT_HOST = "exportHost"
        const val EXTRA_EXPORT_TOKEN = "exportToken"
        const val EXTRA_EXPORT_DEMO_TOKEN = "exportDemoToken"
        const val EXTRA_DEPARTMENT = "department"
        const val EXTRA_BUCKET = "bucket"
        const val EXTRA_EXPORT = "export"
        private const val TAG = "demo"
    }
}
