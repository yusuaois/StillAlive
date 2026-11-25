package com.yusuaois.stillalive.core.permissions

import android.app.Activity
import android.content.Intent
import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.model.text.LocalizedText
import kotlinx.coroutines.flow.StateFlow

/** System settings screens the app can open when a runtime request is no longer possible. */
enum class SettingsScreen { APP_NOTIFICATIONS, APP_DETAILS, BATTERY_OPTIMIZATION, FULL_SCREEN_INTENT }

/** What the UI has to do to obtain a capability. */
sealed interface CapabilityRequest {
    /** Ask with the Activity Result API (`RequestPermission`). */
    data class Runtime(val permission: String) : CapabilityRequest

    /** Only the user can change it in the system settings (permanently denied, switched off, optional setting). */
    data class Settings(val screen: SettingsScreen) : CapabilityRequest

    /** Already usable. */
    data object None : CapabilityRequest

    /** Not supported on this device or not implemented yet; nothing to request. */
    data object Unavailable : CapabilityRequest
}

/**
 * Capability status for the runtime and the UI. Plugins see only the status map; missing required capabilities put
 * them into NEEDS_PERMISSION, missing optional ones into DEGRADED, never a crash.
 */
interface PermissionManager {
    val status: StateFlow<Map<Capability, CapabilityStatus>>

    /** Re-reads the system state (on resume, after returning from the settings). */
    fun refresh()

    fun rationale(capability: Capability): LocalizedText

    fun request(capability: Capability): CapabilityRequest

    /** Call right before launching the runtime permission dialog. */
    fun onRequesting(permission: String, activity: Activity)

    /** Call with the result of the runtime permission dialog. */
    fun onPermissionResult(permission: String, granted: Boolean, activity: Activity)

    fun settingsIntent(screen: SettingsScreen): Intent
}
