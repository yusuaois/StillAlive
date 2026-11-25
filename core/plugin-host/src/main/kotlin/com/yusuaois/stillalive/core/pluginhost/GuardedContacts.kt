package com.yusuaois.stillalive.core.pluginhost

import com.yusuaois.stillalive.core.model.capability.Capability
import com.yusuaois.stillalive.core.model.capability.CapabilityStatus
import com.yusuaois.stillalive.core.model.capability.isUsable
import com.yusuaois.stillalive.core.pluginapi.ContactChannel
import com.yusuaois.stillalive.core.pluginapi.ContactMessage
import com.yusuaois.stillalive.core.pluginapi.ContactResult
import kotlinx.coroutines.flow.StateFlow

/** The contact port of a plugin that declared SEND_ALERTS: refuses (does not throw) while the permission is missing. */
internal class GuardedContacts(
    private val channel: ContactChannel,
    private val capabilities: StateFlow<Map<Capability, CapabilityStatus>>,
) : ContactChannel {
    override suspend fun send(message: ContactMessage): ContactResult {
        if (capabilities.value[Capability.SEND_ALERTS]?.isUsable != true) return ContactResult.Unavailable("permission missing")
        return channel.send(message)
    }
}
