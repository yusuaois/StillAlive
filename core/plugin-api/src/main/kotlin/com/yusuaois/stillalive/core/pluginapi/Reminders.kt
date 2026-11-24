package com.yusuaois.stillalive.core.pluginapi

import com.yusuaois.stillalive.core.model.text.LocalizedText
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Duration

/** Notification channels of the core; plugin categories get their own channel. */
object CoreChannels {
    const val SERVICE = "core.service"
    const val SAFETY = "core.safety"
    const val SCRIPT = "core.script"
    const val DEBUG = "core.debug"
}

@Serializable
enum class Priority { LOW, NORMAL, HIGH, CRITICAL }

/**
 * A reminder category declared in a plugin manifest; each becomes an Android notification channel. [id] (e.g.
 * `sedentary.break`) lies in the plugin namespace; [channel] defaults to it (scripts share [CoreChannels.SCRIPT]).
 */
@Serializable
data class ReminderCategory(
    val id: String,
    val name: LocalizedText,
    val description: LocalizedText,
    val defaultPriority: Priority = Priority.NORMAL,
    val channel: String = id,
)

@Serializable
sealed interface Trigger {
    @Serializable @SerialName("now")
    data object Now : Trigger

    @Serializable @SerialName("at")
    data class At(val epochMs: Long) : Trigger
}

/**
 * Text of a reminder. [mergeHint] lets a plugin provide the combined text when its reminder is merged with another
 * category (e.g. sedentary + hydration: "Stand up, take a walk — and grab a glass of water").
 */
@Serializable
data class ReminderContent(
    val title: LocalizedText,
    val body: LocalizedText,
    val mergeHint: Map<String, ReminderContent> = emptyMap(),
)

@Serializable
sealed interface ReminderAction {
    val id: String
    val label: LocalizedText

    /** Re-schedules the same reminder [duration] later (handled by the engine). */
    @Serializable @SerialName("snooze")
    data class Snooze(override val id: String, override val label: LocalizedText, val duration: Duration) : ReminderAction

    /** The user saw it; the notification is removed. */
    @Serializable @SerialName("acknowledge")
    data class Acknowledge(override val id: String, override val label: LocalizedText) : ReminderAction

    /** Calls the owning plugin's action [actionName] with [args] (e.g. hydration "+250 ml"). */
    @Serializable @SerialName("invoke")
    data class Invoke(override val id: String, override val label: LocalizedText, val actionName: String, val args: JsonObject = JsonObject(emptyMap())) : ReminderAction
}

/**
 * Escalation of a CRITICAL reminder while nobody answers: each step is due [EscalationStep.after] the first showing;
 * any answer, resolve or cancel ends it. For every step the engine routes [ACTION] (args `step`, `kind`) to the plugin.
 */
@Serializable
data class EscalationPlan(val steps: List<EscalationStep>) {
    init {
        require(steps.zipWithNext().all { (a, b) -> a.after < b.after }) { "Escalation steps must come in order" }
    }

    companion object {
        const val ACTION = "escalation"
    }
}

@Serializable
data class EscalationStep(val after: Duration, val kind: Kind) {
    /** RENOTIFY: show again with sound. FULL_SCREEN: show as a full-screen alert (or a loud heads-up). CONTACT: the plugin contacts someone. */
    enum class Kind { RENOTIFY, FULL_SCREEN, CONTACT }
}

/**
 * A reminder a plugin asks for; serializable because pending reminders are persisted. [flex] is the delay an adaptive
 * policy may use; it expires [expiresAfter] on screen, or that long after its trigger if it could not be shown.
 */
@Serializable
data class ReminderRequest(
    val key: String,
    val category: String,
    val priority: Priority = Priority.NORMAL,
    val trigger: Trigger = Trigger.Now,
    val flex: Duration = Duration.ZERO,
    val content: ReminderContent,
    val actions: List<ReminderAction> = emptyList(),
    val expiresAfter: Duration? = null,
    val context: Map<String, JsonPrimitive> = emptyMap(),
    val escalation: EscalationPlan? = null,
) {
    init {
        require(key.isNotBlank()) { "Reminder key must not be blank" }
        require(actions.size <= 3) { "At most 3 actions per notification" }
        require(escalation == null || priority == Priority.CRITICAL) { "Escalation is reserved for CRITICAL reminders" }
    }
}

/** Outcome kinds recorded as `core.reminder.<name>` events. */
enum class ReminderOutcomeKind(val eventName: String) {
    SCHEDULED("scheduled"), DEFERRED("deferred"), SUPPRESSED("suppressed"), CANCELLED("cancelled"),
    FIRED("fired"), SHOWN("shown"), BLOCKED("blocked"), ACTION("action"), DISMISSED("dismissed"),
    EXPIRED("expired"), AUTO_RESOLVED("auto_resolved"), ESCALATED("escalated"),
}

data class ReminderOutcome(
    val reminderId: String,
    val key: String,
    val kind: ReminderOutcomeKind,
    val at: Long,
    val actionId: String? = null,
    val latencyMs: Long? = null,
)

/** Reminder access of one plugin; all delivery decisions are taken by the ReminderEngine. */
interface ReminderClient {
    /** Schedules or updates (same key) a reminder. */
    suspend fun schedule(request: ReminderRequest)

    suspend fun cancel(key: String)

    /** The condition no longer applies (e.g. the user stood up): removes the notification, records auto_resolved. */
    suspend fun resolve(key: String, reason: String? = null)

    /** Outcomes of this plugin's reminders. */
    fun outcomes(): Flow<ReminderOutcome>
}
