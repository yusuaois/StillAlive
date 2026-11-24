package com.yusuaois.stillalive.core.pluginapi

import com.yusuaois.stillalive.core.model.text.LocalizedText

/**
 * A message to a person the user chose, sent in the app language. The text must not carry a location or health
 * data; the safety check sends only "no activity signal since HH:MM, no answer to the check".
 */
data class ContactMessage(val name: String, val phone: String, val text: LocalizedText)

/** Outcome of a contact message; [Unavailable] = no permission, no SMS on this device, or the send failed. */
sealed interface ContactResult {
    data object Sent : ContactResult
    data class Unavailable(val reason: String) : ContactResult
}

/** Port: the Android implementation sends an SMS (`:core:platform`); needs the capability SEND_ALERTS. */
fun interface ContactChannel {
    suspend fun send(message: ContactMessage): ContactResult
}

object NoContactChannel : ContactChannel {
    override suspend fun send(message: ContactMessage): ContactResult = ContactResult.Unavailable("no contact channel")
}
