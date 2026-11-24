package com.yusuaois.stillalive.core.model.capability

import kotlinx.serialization.Serializable

/**
 * System capabilities backed by Android permissions or settings. [NETWORK] is granted at install time and only shows
 * which plugin talks to the network; [HEALTH_CONNECT_HYDRATION] is reserved.
 */
@Serializable
enum class Capability {
    NOTIFICATIONS,
    ACTIVITY_RECOGNITION,
    BACKGROUND_SENSING,
    IGNORE_BATTERY_OPTIMIZATIONS,

    HEALTH_CONNECT_HYDRATION,

    SEND_ALERTS,

    FULL_SCREEN_ALERTS,

    NETWORK,
}

@Serializable
enum class CapabilityStatus { GRANTED, DENIED, PERMANENTLY_DENIED, NOT_APPLICABLE }

val CapabilityStatus.isUsable: Boolean get() = this == CapabilityStatus.GRANTED || this == CapabilityStatus.NOT_APPLICABLE
