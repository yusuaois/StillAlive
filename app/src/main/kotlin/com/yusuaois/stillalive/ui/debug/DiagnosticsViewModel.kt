package com.yusuaois.stillalive.ui.debug

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yusuaois.stillalive.core.platform.AppState
import com.yusuaois.stillalive.core.platform.diagnostics.DeviceCheck
import com.yusuaois.stillalive.core.platform.diagnostics.DeviceCheckState
import com.yusuaois.stillalive.core.platform.diagnostics.DeviceCheckTask
import com.yusuaois.stillalive.core.platform.diagnostics.LongRunTest
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RuntimeController
import com.yusuaois.stillalive.core.sensing.diagnostics.LongRunReport
import com.yusuaois.stillalive.di.ApplicationScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/** Device check, long-run test and the wake-lock switch on the debug page. */
@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    private val deviceCheck: DeviceCheck,
    private val longRun: LongRunTest,
    private val appState: AppState,
    controller: RuntimeController,
    @ApplicationScope private val appScope: CoroutineScope,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val check: StateFlow<DeviceCheckState> = deviceCheck.state
    val longRunActive: StateFlow<LongRunTest.Active?> = longRun.active
    val longRunReport: StateFlow<Pair<File, LongRunReport>?> = longRun.lastReport
    val wakeLock: StateFlow<Boolean> = appState.cpuWakeLock

    val liveSensing: StateFlow<Boolean> = combine(controller.session, appState.sensingEnabled) { s, on -> s?.realm == Realm.LIVE && on }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun runMotionTest() = deviceCheck.run(DeviceCheckTask.MOTION, appScope)
    fun runStepTest() = deviceCheck.run(DeviceCheckTask.STEPS, appScope)
    fun shareCheck() { deviceCheck.state.value.file?.let { context.startActivity(deviceCheck.shareIntent(it)) } }

    fun startLongRun() { longRun.start() }

    /** Needs the LIVE session (the button is disabled otherwise). */
    fun stopLongRun() {
        appScope.launch { longRun.stop() }
    }

    fun shareLongRun() { longRun.lastReport.value?.let { context.startActivity(longRun.shareIntent(it.first)) } }

    fun setWakeLock(enabled: Boolean) = appState.setCpuWakeLock(enabled)
}
