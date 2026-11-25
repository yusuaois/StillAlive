package com.yusuaois.stillalive.core.runtime.history

import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.runtime.RuntimeSession
import com.yusuaois.stillalive.core.runtime.timeline.PostureTimeline
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random

/**
 * Simulates [DemoHistoryConfig.days] past days through the session's real plugins and ReminderEngine before today's
 * replay: writes synthetic posture timelines via the `ActivityRecorder`, advances the virtual clock to [until], and may
 * switch `session.presenter` to a simulated user (the session switches it back).
 */
interface HistorySimulator {
    suspend fun preRoll(session: RuntimeSession, config: DemoHistoryConfig, until: Long): HistoryReport
}

/** Pre-roll settings: [days] simulated days before today (0 = off, at most 60); a fixed [seed] gives the same history. */
data class DemoHistoryConfig(
    val days: Int,
    val seed: Long,
    val template: DayTemplate,
    val perturbation: DayPerturbation,
    val reactions: ReactionModel,
) {
    init {
        require(days in 0..60) { "days must be within 0..60" }
    }
}

/** The planned day, written with the posture-timeline DSL (v1: office-day template). */
interface DayTemplate {
    val id: String
    fun plan(date: LocalDate, zone: ZoneId): PostureTimeline

    /** What the simulated user does without being reminded that day (e.g. drinking at meals); default: nothing. */
    fun actions(date: LocalDate, zone: ZoneId, random: Random): List<ScheduledAction> = emptyList()
}

/** A plugin action the simulated user performs at [at] on their own; it reaches the plugin with origin SIMULATED. */
data class ScheduledAction(val at: Long, val plugin: PluginId, val action: String, val args: JsonObject = JsonObject(emptyMap()))

/** Seeded daily variation: start time, block lengths, extra breaks. */
fun interface DayPerturbation {
    fun perturb(plan: PostureTimeline, random: Random): PostureTimeline

    companion object {
        val NONE = DayPerturbation { plan, _ -> plan }
    }
}

/** A reminder as the simulated user sees it: its category and the IDs of its buttons (e.g. `snooze`, `log`, `later`). */
data class ShownReminder(
    val reminderId: String,
    val plugin: PluginId,
    val category: String,
    val actionIds: List<String>,
    val shownAt: Long,
    val posture: Posture,
)

/** What the simulated user does; travels the normal paths (engine user actions, plugin actions, timeline breaks). */
sealed interface SimulatedReaction {
    /** No reaction: the reminder expires or is auto-resolved. */
    data object Ignore : SimulatedReaction

    data class Dismiss(val afterMs: Long) : SimulatedReaction

    /** Presses the button [actionId] (snooze, "+250 ml", …). */
    data class Action(val actionId: String, val afterMs: Long) : SimulatedReaction

    /** Follows the advice: a break of [breakMs] is inserted into the remaining day after [afterMs]. */
    data class Comply(val afterMs: Long, val breakMs: Long) : SimulatedReaction
}

/** Simple probabilistic model of the user's response to reminders. */
fun interface ReactionModel {
    fun react(reminder: ShownReminder, random: Random): SimulatedReaction
}

data class HistoryReport(val days: Int, val from: Long, val to: Long, val remindersShown: Int, val reactions: Map<String, Int>)
