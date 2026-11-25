package com.yusuaois.stillalive.core.runtime.history

import com.yusuaois.stillalive.core.common.time.VirtualClock
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.runtime.CoreIds
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.ml.smoothing.PostureMapper
import com.yusuaois.stillalive.core.notify.DeliveryResult
import com.yusuaois.stillalive.core.notify.NotificationPresenter
import com.yusuaois.stillalive.core.notify.PresentedNotification
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import com.yusuaois.stillalive.core.runtime.RuntimeSession
import com.yusuaois.stillalive.core.runtime.timeline.PostureTimeline
import com.yusuaois.stillalive.core.runtime.timeline.TimelineSpan
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.random.Random

/**
 * Writes each day's perturbed template timeline through the `ActivityRecorder` while the virtual clock jumps from event
 * to event ([VirtualClock.nextWakeup]), waiting for quiescence after each step so a seed always gives the same history.
 * Reminders go to a [SimulatedUser] instead of Android; its reactions travel the normal paths, flagged simulated.
 */
class SyntheticHistorySimulator : HistorySimulator {

    override suspend fun preRoll(session: RuntimeSession, config: DemoHistoryConfig, until: Long): HistoryReport {
        val clock = session.clock as? VirtualClock ?: error("The demo history needs a virtual clock")
        val zone = clock.zone
        val random = Random(config.seed)
        val from = clock.now()
        var day: DayRun? = null
        val user = SimulatedUser(session, config.reactions, random) { at, breakMs -> day?.insertBreak(at, breakMs) }
        session.presenter.switchTo(user)
        session.awaitQuiescence()

        var date = localDate(from, zone)
        val today = localDate(until, zone)
        val first = date
        while (date < today) {
            session.reportPreRollProgress(ChronoUnit.DAYS.between(first, date).toFloat() / config.days)
            val plan = config.perturbation.perturb(config.template.plan(date, zone), random).merged()
            val run = DayRun(plan).also { day = it }
            val actions = config.template.actions(date, zone, random).sortedBy { it.at }.toMutableList()
            val dayEnd = minOf(date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), until)
            while (true) {
                val now = clock.now()
                if (run.apply(now, session)) session.awaitQuiescence()
                user.applyDue(now)
                while (actions.isNotEmpty() && actions.first().at <= now) {
                    val a = actions.removeAt(0)
                    session.host.invokeAction(a.plugin, PluginAction(a.action, a.args, ActionOrigin.SIMULATED))
                    session.awaitQuiescence()
                }
                if (run.apply(now, session)) session.awaitQuiescence()
                if (now >= dayEnd) break
                val next = listOfNotNull(run.nextChange(now), user.nextAt(), actions.firstOrNull()?.at, clock.nextWakeup(), dayEnd)
                    .filter { it > now }.min()
                clock.advanceTo(next)
                session.awaitQuiescence()
            }
            date = date.plusDays(1)
        }
        day = null
        session.recorder.stop(clock.now())
        session.awaitQuiescence()
        while (clock.now() < until) {
            val now = clock.now()
            val next = listOfNotNull(user.nextAt(), clock.nextWakeup(), until).filter { it > now }.min()
            clock.advanceTo(next)
            session.awaitQuiescence()
            user.applyDue(clock.now())
        }
        return HistoryReport(
            days = config.days, from = from, to = clock.now(), remindersShown = user.shown, reactions = user.reactionCounts(),
        )
    }

    private fun localDate(at: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
}

/**
 * One simulated day: the planned spans plus breaks inserted when the simulated user follows a reminder; sensing is off
 * outside the planned spans. Walking spans yield synthetic `core.activity.steps` points, one per [STEP_CHUNK_MS].
 */
internal class DayRun(private val plan: PostureTimeline) {
    private data class Override(val start: Long, val end: Long, val activity: ActivityClass)

    private val overrides = mutableListOf<Override>()
    private var recorded: ActivityClass? = null
    private var stopped = false
    private var stepsFrom: Long? = null
    private var cadence = 0.0

    /** A break (walking) of [durationMs] from [at] on, within the planned day. */
    @Synchronized
    fun insertBreak(at: Long, durationMs: Long) {
        val start = maxOf(at, plan.start)
        val end = minOf(at + durationMs, plan.end)
        if (end > start) overrides += Override(start, end, ActivityClass.WALKING)
    }

    @Synchronized
    fun activityAt(t: Long): ActivityClass? = overrides.lastOrNull { t >= it.start && t < it.end }?.activity ?: plan.spanAt(t)?.activity

    /** The next time after [now] at which the activity changes, or the next step chunk ends while walking. */
    @Synchronized
    fun nextChange(now: Long): Long? {
        val boundaries = plan.spans.flatMap { listOf(it.start, it.end) } + overrides.flatMap { listOf(it.start, it.end) }
        val current = activityAt(now)
        val change = boundaries.filter { it > now }.sorted().firstOrNull { activityAt(it) != current }
        val chunk = stepsFrom?.let { it + STEP_CHUNK_MS }?.takeIf { it > now }
        return listOfNotNull(change, chunk).minOrNull()
    }

    /** Writes the activity at [now] if it changed and stops sensing when the day's timeline is over; true if it wrote. */
    suspend fun apply(now: Long, session: RuntimeSession): Boolean {
        val activity = activityAt(now)
        val wroteSteps = steps(now, activity, session)
        return wroteSteps or when {
            activity != null && activity != recorded -> {
                session.recorder.record(now, activity, PostureMapper.map(activity), TimelineSpan.DEFAULT_CONFIDENCE)
                recorded = activity
                stopped = false
                true
            }
            activity == null && now >= plan.end && !stopped -> {
                session.recorder.stop(now)
                recorded = null
                stopped = true
                true
            }
            else -> false
        }
    }

    /** Turns the walking time since [stepsFrom] into step points (one per chunk), then starts or ends a walk. */
    private suspend fun steps(now: Long, activity: ActivityClass?, session: RuntimeSession): Boolean {
        var wrote = false
        var from = stepsFrom
        while (from != null && from < now) {
            val to = minOf(from + STEP_CHUNK_MS, now)
            val steps = Math.round(cadence * (to - from) / 60_000.0).toDouble()
            if (steps > 0) {
                session.hub.pushPoint(MetricPoint(CoreIds.STEPS, from, steps))
                wrote = true
            }
            from = to
        }
        val walking = activity != null && activity in WALKS
        stepsFrom = if (walking) now else null
        if (activity != null && walking) cadence = cadenceOf(activity, now)
        return wrote
    }

    private companion object {
        const val STEP_CHUNK_MS = 30_000L
        val WALKS = setOf(ActivityClass.WALKING, ActivityClass.WALKING_UPSTAIRS, ActivityClass.WALKING_DOWNSTAIRS)

        /** Deterministic per walk: level 100–112 steps/min, stairs 90. */
        fun cadenceOf(activity: ActivityClass, at: Long): Double =
            if (activity == ActivityClass.WALKING) 100.0 + Math.floorMod(at / 60_000, 13L) else 90.0
    }
}

/**
 * The engine's presenter during the pre-roll: every shown reminder (a merged one reacts as its first) goes to the
 * [ReactionModel]; [applyDue] carries out the reaction at its time (button, swipe or a break via [comply]). A
 * notification that disappears first cancels its pending reaction.
 */
internal class SimulatedUser(
    private val session: RuntimeSession,
    private val model: ReactionModel,
    private val random: Random,
    private val comply: (at: Long, breakMs: Long) -> Unit,
) : NotificationPresenter {
    private data class Planned(val at: Long, val notificationId: Int, val reminderId: String, val reaction: SimulatedReaction)

    private val planned = mutableListOf<Planned>()
    private val counts = mutableMapOf<String, Int>()

    @Volatile
    var shown = 0
        private set

    override suspend fun show(notification: PresentedNotification): DeliveryResult {
        val now = session.clock.now()
        val reminderId = notification.reminderIds.first()
        val view = session.engine.active.value.firstOrNull { it.id == reminderId }
        val reminder = ShownReminder(
            reminderId = reminderId,
            plugin = view?.plugin ?: PluginId.CORE,
            category = view?.category ?: notification.channel,
            actionIds = notification.actions.filter { it.reminderId == reminderId }.map { it.actionId },
            shownAt = now,
            posture = session.hub.posture().value.posture,
        )
        val reaction = model.react(reminder, random)
        synchronized(planned) {
            shown++
            counts.merge(reaction::class.simpleName.orEmpty().lowercase(), 1, Int::plus)
            val after = when (reaction) {
                SimulatedReaction.Ignore -> null
                is SimulatedReaction.Dismiss -> reaction.afterMs
                is SimulatedReaction.Action -> reaction.afterMs
                is SimulatedReaction.Comply -> reaction.afterMs
            }
            if (after != null) planned += Planned(now + after, notification.notificationId, reminderId, reaction)
        }
        return DeliveryResult.Shown
    }

    override suspend fun cancel(notificationId: Int) {
        synchronized(planned) { planned.removeAll { it.notificationId == notificationId && it.reaction !is SimulatedReaction.Comply } }
    }

    override suspend fun ensureChannels(categories: List<ReminderCategory>) = Unit

    fun nextAt(): Long? = synchronized(planned) { planned.minOfOrNull { it.at } }

    /** Carries out the reactions due at [now], earliest first, each one processed completely before the next. */
    suspend fun applyDue(now: Long) {
        while (true) {
            val next = synchronized(planned) { planned.filter { it.at <= now }.minByOrNull { it.at }?.also { planned.remove(it) } } ?: return
            when (val r = next.reaction) {
                SimulatedReaction.Ignore -> Unit
                is SimulatedReaction.Dismiss -> session.engine.onUserAction(next.reminderId, null, simulated = true)
                is SimulatedReaction.Action -> session.engine.onUserAction(next.reminderId, r.actionId, simulated = true)
                is SimulatedReaction.Comply -> comply(next.at, r.breakMs)
            }
            session.awaitQuiescence()
        }
    }

    fun reactionCounts(): Map<String, Int> = synchronized(planned) { counts.toMap() }
}
