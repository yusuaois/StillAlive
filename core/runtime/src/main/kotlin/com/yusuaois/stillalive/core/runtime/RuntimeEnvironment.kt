package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.common.AppDispatchers
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.notify.NoWakeup
import com.yusuaois.stillalive.core.notify.NotificationPresenter
import com.yusuaois.stillalive.core.notify.WakeupScheduler
import com.yusuaois.stillalive.core.pluginapi.PluginFactory
import com.yusuaois.stillalive.core.pluginhost.DashboardStore
import com.yusuaois.stillalive.core.pluginhost.PluginEnablementStore
import com.yusuaois.stillalive.core.pluginhost.SettingsStore
import com.yusuaois.stillalive.core.runtime.history.HistorySimulator
import com.yusuaois.stillalive.core.scripting.InMemoryScriptLogStore
import com.yusuaois.stillalive.core.scripting.InMemoryScriptStore
import com.yusuaois.stillalive.core.scripting.ScriptLogStore
import com.yusuaois.stillalive.core.scripting.ScriptStore
import com.yusuaois.stillalive.core.sensing.pipeline.SensingPipeline
import com.yusuaois.stillalive.core.sensing.replay.ReplayLibrary
import com.yusuaois.stillalive.core.sensing.replay.Scenario
import kotlinx.coroutines.flow.StateFlow
import java.time.ZoneId

/** Port: replay data and scenarios (APK assets in the app, files in tests). */
interface ReplayCatalog {
    val scenarioIds: List<String>
    fun library(): ReplayLibrary
    fun scenario(id: String): Scenario
}

/** Process-wide dependencies of the runtime; the app binds the Android implementations, tests the fakes. */
class RuntimeEnvironment(
    val storage: RealmStoresFactory,
    val plugins: () -> List<PluginFactory>,
    val settingsStore: SettingsStore,
    val dashboard: DashboardStore,
    val enablement: PluginEnablementStore,
    val capabilities: StateFlow<Map<Capability, CapabilityStatus>>,
    val presenter: NotificationPresenter,
    val liveClock: Clock,
    val zone: () -> ZoneId,
    val pipelineFactory: (Realm) -> SensingPipeline,
    val modelId: (Realm) -> String,
    val replayCatalog: ReplayCatalog?,
    val dispatchers: AppDispatchers,
    val wallTime: WallTimeSource,
    val logger: Logger,
    val idGenerator: () -> String,
    val liveWakeup: WakeupScheduler = NoWakeup,
    val historySimulator: HistorySimulator? = null,
    val scripts: ScriptStore = InMemoryScriptStore(),
    val scriptLogs: ScriptLogStore = InMemoryScriptLogStore(),
    val contacts: com.yusuaois.stillalive.core.pluginapi.ContactChannel = com.yusuaois.stillalive.core.pluginapi.NoContactChannel,
    val replayRandomSeed: Long = 2026L,
    val liveRandomSeed: Long? = null,
)
