package com.yusuaois.stillalive.core.platform

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App flags that the boot receiver and the sensing service read synchronously: live sensing on, onboarding done,
 * and whether live sensing holds a partial wake lock. Backed by SharedPreferences.
 */
class AppState(context: Context) {
    private val prefs = context.getSharedPreferences("app_state", Context.MODE_PRIVATE)
    private val sensing = MutableStateFlow(prefs.getBoolean(KEY_SENSING, false))
    private val onboarding = MutableStateFlow(prefs.getBoolean(KEY_ONBOARDING, false))
    private val wakeLock = MutableStateFlow(prefs.getBoolean(KEY_WAKE_LOCK, true))

    val sensingEnabled: StateFlow<Boolean> = sensing.asStateFlow()
    val onboardingDone: StateFlow<Boolean> = onboarding.asStateFlow()
    val cpuWakeLock: StateFlow<Boolean> = wakeLock.asStateFlow()

    fun setSensingEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_SENSING, enabled) }
        sensing.value = enabled
    }

    fun setOnboardingDone(done: Boolean) {
        prefs.edit { putBoolean(KEY_ONBOARDING, done) }
        onboarding.value = done
    }

    fun setCpuWakeLock(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_WAKE_LOCK, enabled) }
        wakeLock.value = enabled
    }

    private companion object {
        const val KEY_SENSING = "sensing_enabled"
        const val KEY_ONBOARDING = "onboarding_done"
        const val KEY_WAKE_LOCK = "cpu_wake_lock"
    }
}
