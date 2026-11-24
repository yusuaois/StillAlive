package com.yusuaois.stillalive.core.notify

import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.pluginapi.ReminderRequest
import com.yusuaois.stillalive.core.model.data.DndWindow
import java.time.ZoneId

/** A reminder that has become due; [staleAt] (epoch ms, null = never) is when it is no longer worth delivering. */
data class DueReminder(val id: String, val plugin: PluginId, val request: ReminderRequest, val requestedAt: Long, val dueAt: Long) {
    val staleAt: Long? get() = request.expiresAfter?.let { requestedAt + it.inWholeMilliseconds }
}

/** What the engine knows when a reminder becomes due; [firedLastHour] holds fired times per category. */
data class PolicyContext(
    val now: Long,
    val zone: ZoneId,
    val settings: ReminderPolicySettings,
    val lastFiredAt: Long?,
    val firedLastHour: Map<String, List<Long>>,
)

sealed interface PolicyDecision {
    data object Deliver : PolicyDecision
    data class DeferUntil(val at: Long, val reason: String) : PolicyDecision
    data class Suppress(val reason: String) : PolicyDecision
}

/** One rule of the chain; the adaptive timing policy plugs in as one of them. */
fun interface ReminderPolicy {
    fun evaluate(candidate: DueReminder, ctx: PolicyContext): PolicyDecision
}

/** Evaluates the rules in order; the first decision other than Deliver wins. CRITICAL bypasses everything. */
class PolicyChain(private val rules: List<ReminderPolicy>) : ReminderPolicy {
    override fun evaluate(candidate: DueReminder, ctx: PolicyContext): PolicyDecision {
        if (candidate.request.priority == Priority.CRITICAL) return PolicyDecision.Deliver
        for (rule in rules) {
            val decision = rule.evaluate(candidate, ctx)
            if (decision != PolicyDecision.Deliver) return decision
        }
        return PolicyDecision.Deliver
    }

    companion object {
        fun standard(adaptive: ReminderPolicy = ReminderPolicy { _, _ -> PolicyDecision.Deliver }) =
            PolicyChain(listOf(DndPolicy, MinGapPolicy, CategoryRatePolicy, adaptive))
    }
}

/**
 * Do-Not-Disturb: inside any window the reminder is deferred to the end of the quiet period (overlapping or adjoining
 * windows count as one), or suppressed if it would be stale by then. The reason code is `quiet_hours`.
 */
object DndPolicy : ReminderPolicy {
    override fun evaluate(candidate: DueReminder, ctx: PolicyContext): PolicyDecision {
        val end = DndWindow.quietUntil(ctx.settings.dnd, ctx.now, ctx.zone) ?: return PolicyDecision.Deliver
        val stale = candidate.staleAt
        return if (stale != null && stale <= end) PolicyDecision.Suppress(QUIET_HOURS) else PolicyDecision.DeferUntil(end, QUIET_HOURS)
    }

    const val QUIET_HOURS = "quiet_hours"
}

/** Keeps a minimum gap between any two notifications. */
object MinGapPolicy : ReminderPolicy {
    override fun evaluate(candidate: DueReminder, ctx: PolicyContext): PolicyDecision {
        val last = ctx.lastFiredAt ?: return PolicyDecision.Deliver
        val earliest = last + ctx.settings.minGapMs
        return if (ctx.now < earliest) PolicyDecision.DeferUntil(earliest, "min_gap") else PolicyDecision.Deliver
    }
}

/** At most N notifications per category per hour. */
object CategoryRatePolicy : ReminderPolicy {
    override fun evaluate(candidate: DueReminder, ctx: PolicyContext): PolicyDecision {
        val fired = ctx.firedLastHour[candidate.request.category].orEmpty()
        if (fired.size < ctx.settings.perCategoryPerHour) return PolicyDecision.Deliver
        return PolicyDecision.DeferUntil(fired.min() + 3_600_000L, "category_rate")
    }
}
