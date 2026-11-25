package com.yusuaois.stillalive.core.permissions

import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus

/** Everything the status depends on, read from the system by [AndroidPermissionManager]. */
data class PermissionFacts(
    val sdk: Int,
    val postNotificationsGranted: Boolean,
    val notificationsEnabled: Boolean,
    val activityRecognitionGranted: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val notificationsPermanentlyDenied: Boolean,
    val activityRecognitionPermanentlyDenied: Boolean,
    val sendSmsGranted: Boolean = false,
    val sendSmsPermanentlyDenied: Boolean = false,
    val hasTelephony: Boolean = true,
    val fullScreenIntentAllowed: Boolean = true,
)

/** Capability to status and request, per API level. Pure, so every API-level branch is unit tested on the JVM. */
object PermissionLogic {
    const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    const val ACTIVITY_RECOGNITION = "android.permission.ACTIVITY_RECOGNITION"
    const val SEND_SMS = "android.permission.SEND_SMS"

    fun status(f: PermissionFacts): Map<Capability, CapabilityStatus> = Capability.entries.associateWith { status(it, f) }

    /** Status of one capability; on API 34+ background sensing (a health foreground service) needs activity recognition. */
    fun status(capability: Capability, f: PermissionFacts): CapabilityStatus = when (capability) {
        Capability.NOTIFICATIONS -> notifications(f)
        Capability.ACTIVITY_RECOGNITION -> activityRecognition(f)
        Capability.BACKGROUND_SENSING -> if (f.sdk >= 34) activityRecognition(f) else CapabilityStatus.GRANTED
        Capability.IGNORE_BATTERY_OPTIMIZATIONS -> if (f.ignoringBatteryOptimizations) CapabilityStatus.GRANTED else CapabilityStatus.DENIED
        Capability.HEALTH_CONNECT_HYDRATION -> CapabilityStatus.DENIED
        Capability.SEND_ALERTS -> when {
            !f.hasTelephony -> CapabilityStatus.PERMANENTLY_DENIED
            f.sendSmsGranted -> CapabilityStatus.GRANTED
            f.sendSmsPermanentlyDenied -> CapabilityStatus.PERMANENTLY_DENIED
            else -> CapabilityStatus.DENIED
        }
        Capability.FULL_SCREEN_ALERTS -> if (f.sdk < 34 || f.fullScreenIntentAllowed) CapabilityStatus.GRANTED else CapabilityStatus.DENIED
        Capability.NETWORK -> CapabilityStatus.GRANTED
    }

    fun request(capability: Capability, f: PermissionFacts): CapabilityRequest = when (capability) {
        Capability.NOTIFICATIONS -> when (notifications(f)) {
            CapabilityStatus.DENIED -> CapabilityRequest.Runtime(POST_NOTIFICATIONS)
            CapabilityStatus.PERMANENTLY_DENIED -> CapabilityRequest.Settings(SettingsScreen.APP_NOTIFICATIONS)
            else -> CapabilityRequest.None
        }
        Capability.ACTIVITY_RECOGNITION, Capability.BACKGROUND_SENSING -> when (status(capability, f)) {
            CapabilityStatus.DENIED -> CapabilityRequest.Runtime(ACTIVITY_RECOGNITION)
            CapabilityStatus.PERMANENTLY_DENIED -> CapabilityRequest.Settings(SettingsScreen.APP_DETAILS)
            else -> CapabilityRequest.None
        }
        Capability.IGNORE_BATTERY_OPTIMIZATIONS ->
            if (f.ignoringBatteryOptimizations) CapabilityRequest.None else CapabilityRequest.Settings(SettingsScreen.BATTERY_OPTIMIZATION)
        Capability.HEALTH_CONNECT_HYDRATION -> CapabilityRequest.Unavailable
        Capability.SEND_ALERTS -> when {
            !f.hasTelephony -> CapabilityRequest.Unavailable
            f.sendSmsGranted -> CapabilityRequest.None
            f.sendSmsPermanentlyDenied -> CapabilityRequest.Settings(SettingsScreen.APP_DETAILS)
            else -> CapabilityRequest.Runtime(SEND_SMS)
        }
        Capability.FULL_SCREEN_ALERTS ->
            if (f.sdk < 34 || f.fullScreenIntentAllowed) CapabilityRequest.None else CapabilityRequest.Settings(SettingsScreen.FULL_SCREEN_INTENT)
        Capability.NETWORK -> CapabilityRequest.None
    }

    /**
     * Android 11+ shows the dialog at most twice. Permanent denial: denied, no rationale wanted any more, and either
     * asked twice or a rationale was wanted before this request; a first dismissal (back button) does not count.
     */
    fun isPermanentDenial(granted: Boolean, timesAsked: Int, rationaleBefore: Boolean, rationaleAfter: Boolean): Boolean =
        !granted && !rationaleAfter && (timesAsked >= 2 || rationaleBefore)

    private fun notifications(f: PermissionFacts): CapabilityStatus = when {
        f.sdk >= 33 && !f.postNotificationsGranted ->
            if (f.notificationsPermanentlyDenied) CapabilityStatus.PERMANENTLY_DENIED else CapabilityStatus.DENIED
        !f.notificationsEnabled -> CapabilityStatus.PERMANENTLY_DENIED
        else -> CapabilityStatus.GRANTED
    }

    private fun activityRecognition(f: PermissionFacts): CapabilityStatus = when {
        f.sdk < 29 -> CapabilityStatus.NOT_APPLICABLE
        f.activityRecognitionGranted -> CapabilityStatus.GRANTED
        f.activityRecognitionPermanentlyDenied -> CapabilityStatus.PERMANENTLY_DENIED
        else -> CapabilityStatus.DENIED
    }
}
