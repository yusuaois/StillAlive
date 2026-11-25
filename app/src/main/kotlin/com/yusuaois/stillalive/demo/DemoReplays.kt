package com.yusuaois.stillalive.demo

import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.runtime.CoreSettings
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.runtime.RuntimeEnvironment
import com.yusuaois.stillalive.core.runtime.RuntimeSession
import com.yusuaois.stillalive.core.sensing.replay.ReplaySpeed
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** Starts scenario replays with the demo history the user configured (core setting "Demo history", default 14 days). */
@Singleton
class DemoReplays @Inject constructor(private val env: RuntimeEnvironment, private val controller: RuntimeController) {

    /** Replays [scenarioId] on [date] (null = today). */
    suspend fun start(scenarioId: String, speed: ReplaySpeed, date: LocalDate? = null): RuntimeSession {
        val days = CoreSettings.demoHistoryDays(CoreSettings.values(env.settingsStore.observe(PluginId.CORE).first()))
        return controller.startReplay(DemoHistory.replayRequest(scenarioId, speed, days, date))
    }
}
