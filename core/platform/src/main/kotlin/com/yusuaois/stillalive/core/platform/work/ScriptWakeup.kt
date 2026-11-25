package com.yusuaois.stillalive.core.platform.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.common.time.within
import com.yusuaois.stillalive.core.runtime.RuntimeController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

/**
 * Covers time-based script triggers while the process is dead: while scripts exist, a periodic job every 15 minutes
 * (WorkManager's minimum) restarts the process so the LIVE session runs them. The worker does nothing with sensing off.
 */
object ScriptWakeup {
    const val WORK_NAME = "script-wakeup"

    fun update(context: Context, scriptsExist: Boolean) {
        val workManager = WorkManager.getInstance(context)
        if (!scriptsExist) {
            workManager.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<ScriptWakeupWorker>(15, TimeUnit.MINUTES).build()
        workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

/** Waits until the LIVE session runs and gives the scripts' start-up runs a moment to finish. */
class ScriptWakeupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun controller(): RuntimeController
        fun wallTime(): WallTimeSource
        fun appState(): com.yusuaois.stillalive.core.platform.AppState
    }

    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, Dependencies::class.java)
        if (!deps.appState().sensingEnabled.value) return Result.success()
        val wallTime = deps.wallTime()
        wallTime.within(20.seconds) { deps.controller().awaitRunning() } ?: return Result.success()
        wallTime.sleep(SETTLE)
        return Result.success()
    }

    private companion object {
        val SETTLE = 10.seconds
    }
}
