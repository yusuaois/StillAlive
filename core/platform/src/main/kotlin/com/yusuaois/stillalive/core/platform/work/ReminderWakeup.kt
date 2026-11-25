package com.yusuaois.stillalive.core.platform.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.common.time.within
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.notify.WakeupScheduler
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.runtime.RuntimeController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

/**
 * Inexact fallback wake-up for the LIVE realm: (re)schedules one WorkManager request for the earliest due reminder,
 * which restarts a dead process. Cancelled instead when [allowed] (live sensing on) is false.
 */
class WorkManagerWakeupScheduler(private val context: Context, private val clock: Clock, private val allowed: () -> Boolean = { true }) : WakeupScheduler {
    override fun scheduleFallbackWakeup(atEpochMs: Long?) {
        val workManager = WorkManager.getInstance(context)
        if (atEpochMs == null || !allowed()) {
            workManager.cancelUniqueWork(WORK_NAME)
            return
        }
        val delay = (atEpochMs - clock.now()).coerceAtLeast(0)
        val request = OneTimeWorkRequestBuilder<ReminderWakeupWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build()
        workManager.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    companion object {
        const val WORK_NAME = "reminder-wakeup"

        /** Live sensing switched off: a wake-up already queued is dropped. */
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}

/** Keeps the (possibly freshly started) process alive until the engine has handled what is due. */
class ReminderWakeupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun controller(): RuntimeController
        fun wallTime(): WallTimeSource
        fun appState(): AppState
    }

    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, Dependencies::class.java)
        if (!deps.appState().sensingEnabled.value) return Result.success()
        val wallTime = deps.wallTime()
        val session = wallTime.within(20.seconds) { deps.controller().awaitRunning() } ?: return Result.success()
        repeat(MAX_WAIT_S) {
            val now = session.clock.now()
            if (session.engine.active.value.none { it.state == "scheduled" && it.at <= now }) return Result.success()
            wallTime.sleep(1.seconds)
        }
        return Result.success()
    }

    private companion object {
        const val MAX_WAIT_S = 30
    }
}
