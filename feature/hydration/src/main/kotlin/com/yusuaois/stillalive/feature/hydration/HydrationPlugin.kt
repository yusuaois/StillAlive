package com.yusuaois.stillalive.feature.hydration

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.DailyWindow
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginapi.MetricProvider
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.pluginapi.PluginContext
import com.yusuaois.stillalive.core.pluginapi.PluginFactory
import com.yusuaois.stillalive.core.pluginapi.PluginManifest
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.pluginapi.ReminderAction
import com.yusuaois.stillalive.core.pluginapi.ReminderContent
import com.yusuaois.stillalive.core.pluginapi.ReminderOutcome
import com.yusuaois.stillalive.core.pluginapi.ReminderOutcomeKind
import com.yusuaois.stillalive.core.pluginapi.ReminderRequest
import com.yusuaois.stillalive.core.pluginapi.SettingsValues
import com.yusuaois.stillalive.core.pluginapi.StillAlivePlugin
import com.yusuaois.stillalive.core.pluginapi.Trigger
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.days

object HydrationPluginFactory : PluginFactory {
    override val manifest: PluginManifest = HydrationManifest.manifest
    override fun create(): StillAlivePlugin = HydrationPlugin()
}

/**
 * Drink reminders in rounds: while no round is open, [HydrationModel] plans one pending first reminder. A round starts
 * when it is shown, gets at most one follow-up (no answer or "Later") and ends with a drink, Ignore, dismissal or an
 * unanswered follow-up. Drinks can be edited and deleted; derived metrics follow.
 */
internal class HydrationPlugin : StillAlivePlugin {
    override val manifest: PluginManifest = HydrationManifest.manifest

    private class Round(val start: Long, val firstId: String) {
        var followUpAt: Long? = null
        var followUpCause: String? = null
        var followUpId: String? = null
        var timing: Timing? = null
    }

    /** A decision of the adaptive policy, carried to the end of the round it starts; deferred ones are not learned from. */
    private class Timing(val decision: AdaptiveTiming.Decision, val decidedAt: Long, val deadline: Long) {
        var moment = AdaptiveTiming.Moment.NOW
        var releasedAt = decidedAt
        var deferred = false
    }

    private lateinit var ctx: PluginContext
    private var config = HydrationConfig()
    private var lastIntakeAt: Long? = null
    private var lastRoundAt: Long? = null
    private var round: Round? = null
    private var reason: ReminderReason? = null
    private var plannedReason: ReminderReason = ReminderReason.SMART_DEFICIT
    private var heldBack = false

    private var scheduled: Pair<Long, Priority>? = null

    private var latest: Pair<HydrationPlan, Double>? = null
    private var dueAt: Long? = null
    private var dueJob: Job? = null
    private var waiting: Timing? = null
    private var waitJob: Job? = null
    private var released: Timing? = null

    override suspend fun start(ctx: PluginContext) {
        this.ctx = ctx
        config = HydrationSettings.config(ctx.settings.values.value)
        ctx.actions.handle(HydrationIds.ACTION_INTAKE, ::onIntakeAction)
        ctx.actions.handle(HydrationIds.ACTION_EDIT, ::onEditAction)
        ctx.actions.handle(HydrationIds.ACTION_DELETE, ::onDeleteAction)
        ctx.metrics.registerProvider(HydrationIds.PROGRESS, MetricProvider { from, to, _ -> progress(from, to) })
        ctx.metrics.registerProvider(HydrationIds.RESPONSE_RATE, MetricProvider { from, to, _ -> responseRate(from, to) })
        ctx.metrics.registerProvider(HydrationIds.ROUNDS_RESPONDED, MetricProvider { from, to, _ -> roundsResponded(from, to) })
        restore()
        ctx.widgets.update(HydrationManifest.quickAddWidget(config))
        ctx.metrics.push(HydrationIds.GOAL, config.goalMl.toDouble())
        ctx.scope.launch { ctx.settings.values.collect(::onSettings) }
        ctx.scope.launch { ctx.profile.collect { recompute() } }
        ctx.scope.launch { ctx.clock.ticks(HydrationDefaults.RECALCULATION).collect { recompute() } }
        ctx.scope.launch { ctx.clock.ticks(1.days).collect { ctx.metrics.push(HydrationIds.GOAL, config.goalMl.toDouble(), at = it) } }
        ctx.scope.launch { ctx.reminders.outcomes().collect(::onOutcome) }
    }

    /** Restores today's last intake and last round after a restart; a round left open is ended as interrupted. */
    private suspend fun restore() {
        lastIntakeAt = lastIntakeToday()
        val started = ctx.data.events(EventFilter(HydrationIds.ROUND_STARTED.value), TimeRange.Today, 1).lastOrNull()
        val ended = ctx.data.events(EventFilter(HydrationIds.ROUND_ENDED.value), TimeRange.Today, 1).lastOrNull()
        lastRoundAt = started?.at
        if (started != null && (ended == null || ended.at < started.at)) {
            ctx.reminders.cancel(HydrationIds.REMINDER_KEY)
            emitEnd(started.at, RoundEnd.INTERRUPTED, followUp = false, responseMs = null)
        }
    }

    private suspend fun lastIntakeToday(): Long? =
        ctx.data.events(EventFilter(HydrationIds.INTAKE_EVENT.value), TimeRange.Today, 1).lastOrNull()?.at

    private suspend fun onSettings(values: SettingsValues) {
        val updated = HydrationSettings.config(values)
        if (updated == config) return
        val quickAddChanged = updated.quickMl != config.quickMl || updated.glassMl != config.glassMl
        val goalChanged = updated.goalMl != config.goalMl
        config = updated
        if (quickAddChanged) ctx.widgets.update(HydrationManifest.quickAddWidget(config))
        if (goalChanged) ctx.metrics.push(HydrationIds.GOAL, config.goalMl.toDouble())
        scheduled = null
        recompute()
    }

    private suspend fun onIntakeAction(action: PluginAction): ActionResult {
        val ml = action.args["ml"]?.jsonPrimitive?.let { it.intOrNull ?: it.doubleOrNull?.roundToInt() } ?: return ActionResult.Failed("ml is missing")
        if (ml !in 1..HydrationDefaults.MAX_SINGLE_INTAKE_ML) return ActionResult.Failed("ml must be within 1..${HydrationDefaults.MAX_SINGLE_INTAKE_ML}")
        val source = when (action.origin) {
            ActionOrigin.NOTIFICATION -> IntakeSource.NOTIFICATION
            ActionOrigin.WIDGET, ActionOrigin.DEBUG -> IntakeSource.DASHBOARD
            ActionOrigin.SCRIPT -> IntakeSource.SCRIPT
            ActionOrigin.SIMULATED -> IntakeSource.SIMULATED
        }
        recordIntake(ml, source)
        return ActionResult.Done
    }

    private suspend fun recordIntake(ml: Int, source: IntakeSource) {
        val now = ctx.clock.now()
        ctx.events.emit(HydrationIds.INTAKE_EVENT, intakePayload(ml, source.name), at = now)
        lastIntakeAt = now
        round?.let { endRound(RoundEnd.LOGGED, responseMs = now - it.start) }
        scheduled = null
        recompute()
    }

    private suspend fun onEditAction(action: PluginAction): ActionResult {
        val id = action.args["id"]?.jsonPrimitive?.longOrNull ?: return ActionResult.Failed("id is missing")
        val ml = action.args["value"]?.jsonPrimitive?.doubleOrNull?.roundToInt() ?: return ActionResult.Failed("value is missing")
        if (ml !in 1..HydrationDefaults.MAX_SINGLE_INTAKE_ML) return ActionResult.Failed("ml must be within 1..${HydrationDefaults.MAX_SINGLE_INTAKE_ML}")
        val existing = findIntake(id) ?: return ActionResult.Failed("No drink with id $id")
        val at = action.args["at"]?.jsonPrimitive?.longOrNull ?: existing.at
        if (at > ctx.clock.now()) return ActionResult.Failed("A drink cannot lie in the future")
        val source = existing.payload["source"]?.jsonPrimitive?.content ?: IntakeSource.MANUAL.name
        if (!ctx.events.update(id, intakePayload(ml, source), at)) return ActionResult.Failed("No drink with id $id")
        afterCorrection()
        return ActionResult.Done
    }

    private suspend fun onDeleteAction(action: PluginAction): ActionResult {
        val id = action.args["id"]?.jsonPrimitive?.longOrNull ?: return ActionResult.Failed("id is missing")
        findIntake(id) ?: return ActionResult.Failed("No drink with id $id")
        if (!ctx.events.delete(id)) return ActionResult.Failed("No drink with id $id")
        afterCorrection()
        return ActionResult.Done
    }

    private suspend fun findIntake(id: Long): Event? {
        val now = ctx.clock.now()
        return ctx.data.events(EventFilter(HydrationIds.INTAKE_EVENT.value), TimeRange.Absolute(now - CORRECTABLE_MS, now + 1), 10_000).firstOrNull { it.id == id }
    }

    private suspend fun afterCorrection() {
        lastIntakeAt = lastIntakeToday()
        scheduled = null
        recompute()
    }

    private fun intakePayload(ml: Int, source: String) = buildJsonObject {
        put("ml", ml)
        put("source", source)
    }

    /** Goal completion for any range: drunk ÷ the goal valid at the end of the range. */
    private suspend fun progress(from: Long, to: Long): Double? {
        val drunk = ctx.data.query(MetricQuery(HydrationIds.INTAKE, TimeRange.Absolute(from, to), agg = Aggregation.SUM)).value ?: 0.0
        val goal = ctx.data.query(MetricQuery(HydrationIds.GOAL, TimeRange.Absolute(to - GOAL_LOOKBACK_MS, to), agg = Aggregation.LAST)).value
            ?: config.goalMl.toDouble()
        return HydrationKpis.completion(drunk, goal)
    }

    /** Response rate: rounds started in [from, to) with a drink within the response window of their first reminder. */
    private suspend fun responseRate(from: Long, to: Long): Double? {
        val starts = ctx.data.events(EventFilter(HydrationIds.ROUND_STARTED.value), TimeRange.Absolute(from, to), 10_000).map { it.at }
        if (starts.isEmpty()) return null
        val window = config.responseWindow.inWholeMilliseconds
        val drinks = ctx.data.events(EventFilter(HydrationIds.INTAKE_EVENT.value), TimeRange.Absolute(from, to + window + 1), 10_000).map { it.at }
        return HydrationKpis.responseRate(starts, drinks, window)
    }

    /**
     * Counts rounds that *ended* in [from, to) with a drink within the response window; final once the range is over,
     * so an exporter can send it with the bucket.
     */
    private suspend fun roundsResponded(from: Long, to: Long): Double {
        val window = config.responseWindow.inWholeMilliseconds
        return ctx.data.events(EventFilter(HydrationIds.ROUND_ENDED.value), TimeRange.Absolute(from, to), 10_000).count { e ->
            e.payload["reason"]?.jsonPrimitive?.content == RoundEnd.LOGGED.id &&
                (e.payload["responseMs"]?.jsonPrimitive?.longOrNull ?: Long.MAX_VALUE) <= window
        }.toDouble()
    }

    private suspend fun onOutcome(outcome: ReminderOutcome) {
        if (outcome.key != HydrationIds.REMINDER_KEY) return
        val r = round
        when (outcome.kind) {
            ReminderOutcomeKind.FIRED -> if (r == null) scheduled = null
            ReminderOutcomeKind.SHOWN -> when {
                r == null -> startRound(outcome)
                outcome.reminderId != r.firstId && r.followUpId == null -> {
                    r.followUpId = outcome.reminderId
                    ctx.events.emit(
                        HydrationIds.ROUND_FOLLOW_UP,
                        buildJsonObject {
                            put("roundStart", r.start)
                            put("cause", r.followUpCause ?: CAUSE_NO_RESPONSE)
                        },
                        at = outcome.at,
                    )
                    setReason(ReminderReason.FOLLOW_UP, outcome.at)
                }
            }
            ReminderOutcomeKind.ACTION -> if (r != null) {
                when (outcome.actionId) {
                    HydrationIds.BUTTON_LATER -> scheduleFollowUp(r, outcome.at + config.later.inWholeMilliseconds, CAUSE_LATER)
                    HydrationIds.BUTTON_IGNORE -> endRound(RoundEnd.IGNORED)
                }
            }
            ReminderOutcomeKind.DISMISSED -> if (r != null) endRound(RoundEnd.DISMISSED)
            ReminderOutcomeKind.EXPIRED -> when {
                r != null && outcome.reminderId == r.firstId -> Unit
                r != null -> endRound(RoundEnd.NO_RESPONSE)
                outcome.latencyMs == null -> consumedWithoutDelivery(outcome.at)
            }
            ReminderOutcomeKind.SUPPRESSED, ReminderOutcomeKind.BLOCKED ->
                if (r != null) endRound(RoundEnd.NO_RESPONSE) else consumedWithoutDelivery(outcome.at)
            ReminderOutcomeKind.DEFERRED -> if (r == null) {
                released?.deferred = true
                heldBack = true
                setReason(ReminderReason.HELD_BACK, outcome.at)
            }
            else -> Unit
        }
    }

    private suspend fun startRound(outcome: ReminderOutcome) {
        val r = Round(outcome.at, outcome.reminderId)
        r.timing = released
        released = null
        round = r
        lastRoundAt = outcome.at
        scheduled = null
        heldBack = false
        ctx.events.emit(
            HydrationIds.ROUND_STARTED,
            buildJsonObject {
                put("mode", config.mode.name)
                put("reason", plannedReason.name)
            },
            at = outcome.at,
        )
        setReason(ReminderReason.WAITING, outcome.at)
        scheduleFollowUp(r, outcome.at + config.followUp.inWholeMilliseconds, CAUSE_NO_RESPONSE)
    }

    /** Schedules the round's single follow-up at [at]: no answer for the follow-up delay, or "Later" due. */
    private suspend fun scheduleFollowUp(r: Round, at: Long, cause: String) {
        if (r.followUpId != null) return
        r.followUpAt = at
        r.followUpCause = cause
        ctx.reminders.schedule(followUpRequest(at))
        if (cause == CAUSE_LATER) setReason(ReminderReason.FOLLOW_UP, ctx.clock.now())
        ctx.metrics.push(HydrationIds.NEXT_REMINDER, at.toDouble())
    }

    private suspend fun endRound(end: RoundEnd, responseMs: Long? = null) {
        val r = round ?: return
        round = null
        if (end == RoundEnd.LOGGED) ctx.reminders.resolve(HydrationIds.REMINDER_KEY, "intake_recorded")
        else ctx.reminders.cancel(HydrationIds.REMINDER_KEY)
        emitEnd(r.start, end, r.followUpId != null, responseMs)
        r.timing?.takeIf { !it.deferred }?.let { t ->
            val answered = end == RoundEnd.LOGGED && (responseMs ?: Long.MAX_VALUE) <= config.responseWindow.inWholeMilliseconds
            ctx.events.emit(
                HydrationIds.TIMING_OUTCOME,
                buildJsonObject {
                    put("roundStart", r.start)
                    put("situation", t.decision.situation.key)
                    put("arm", t.decision.arm.name)
                    put("moment", t.moment.id)
                    put("waitedMs", t.releasedAt - t.decidedAt)
                    put("answered", if (answered) 1 else 0)
                    put("mode", t.decision.mode.id)
                },
            )
            if (t.decision.mode == AdaptiveTiming.Mode.POLICY) checkGuard()
        }
        scheduled = null
        recompute()
    }

    /** Returns the timing outcomes of the last [AdaptiveTiming.HISTORY] with their mode (missing mode = policy). */
    private suspend fun timingOutcomes(): List<Triple<Long, AdaptiveTiming.Outcome, AdaptiveTiming.Mode>> =
        ctx.data.events(EventFilter(HydrationIds.TIMING_OUTCOME.value), TimeRange.Last(AdaptiveTiming.HISTORY), HISTORY_LIMIT).mapNotNull { e ->
            val arm = e.payload["arm"]?.jsonPrimitive?.content?.let { a -> AdaptiveTiming.Arm.entries.firstOrNull { it.name == a } } ?: return@mapNotNull null
            val key = e.payload["situation"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val mode = e.payload["mode"]?.jsonPrimitive?.content?.let { m -> AdaptiveTiming.Mode.entries.firstOrNull { it.id == m } } ?: AdaptiveTiming.Mode.POLICY
            Triple(e.at, AdaptiveTiming.Outcome(key, arm, e.payload["answered"]?.jsonPrimitive?.intOrNull == 1), mode)
        }.sortedBy { it.first }

    /**
     * Once [AdaptiveTiming.GUARD_ROUNDS] policy rounds have ended since the last check, compares them with "now"; if they
     * did clearly worse, every reminder is sent at once for [AdaptiveTiming.GUARD_PAUSE].
     */
    private suspend fun checkGuard() {
        val now = ctx.clock.now()
        val since = (ctx.storage.get(GUARD_SINCE) as? JsonPrimitive)?.longOrNull ?: Long.MIN_VALUE
        val outcomes = timingOutcomes()
        val recent = outcomes.filter { (at, _, mode) -> at > since && mode == AdaptiveTiming.Mode.POLICY }.map { it.second }
        if (recent.size < AdaptiveTiming.GUARD_ROUNDS) return
        ctx.storage.set(GUARD_SINCE, JsonPrimitive(now))
        val check = AdaptiveTiming.guardCheck(recent, outcomes.map { it.second })
        if (!check.trips) return
        val until = now + AdaptiveTiming.GUARD_PAUSE.inWholeMilliseconds
        ctx.storage.set(GUARD_UNTIL, JsonPrimitive(until))
        ctx.events.emit(
            HydrationIds.TIMING_GUARD,
            buildJsonObject {
                put("rounds", check.rounds)
                put("answered", check.answered)
                put("expectedNow", check.expectedNow)
                put("until", until)
            },
            at = now,
        )
    }

    private suspend fun emitEnd(start: Long, end: RoundEnd, followUp: Boolean, responseMs: Long?) {
        ctx.events.emit(
            HydrationIds.ROUND_ENDED,
            buildJsonObject {
                put("roundStart", start)
                put("reason", end.id)
                put("followUp", followUp)
                responseMs?.let { put("responseMs", it) }
            },
        )
    }

    private suspend fun consumedWithoutDelivery(at: Long) {
        released = null
        lastRoundAt = at
        scheduled = null
        heldBack = false
        recompute()
    }

    private suspend fun setReason(value: ReminderReason, at: Long) {
        if (value == reason) return
        reason = value
        ctx.states.set(HydrationIds.REMINDER_REASON, value.name, at)
    }

    private suspend fun recompute() {
        val now = ctx.clock.now()
        val zone = ctx.clock.zone
        val awake = todaysAwakeWindow(ctx.profile.value.awake, now, zone)
        val dayStart = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val intake = ctx.data.query(MetricQuery(HydrationIds.INTAKE, TimeRange.Today, agg = Aggregation.SUM)).value ?: 0.0
        val stepsToday = ctx.data.query(MetricQuery(HydrationIds.STEPS, TimeRange.Today, agg = Aggregation.SUM)).value ?: 0.0
        val recentSteps = ctx.data.query(MetricQuery(HydrationIds.STEPS, TimeRange.Last(HydrationDefaults.ACTIVITY_WINDOW), agg = Aggregation.SUM)).value ?: 0.0
        val open = now < awake.last + 1
        val state = HydrationState(
            now = now,
            awakeStart = awake.first.takeIf { open },
            awakeEnd = (awake.last + 1).takeIf { open },
            intakeTodayMl = intake,
            stepsToday = stepsToday,
            recentSteps = recentSteps,
            lastReference = listOfNotNull(lastRoundAt, lastIntakeAt).filter { it >= dayStart }.maxOrNull(),
        )
        val plan = HydrationModel.plan(state, config)
        ctx.metrics.push(HydrationIds.EXPECTED, plan.expectedMl, now)
        ctx.metrics.push(HydrationIds.DEFICIT, plan.deficitMl, now)
        ctx.metrics.push(HydrationIds.ACTIVITY_EXTRA, plan.activityExtraMl, now)
        latest = plan to intake
        val r = round
        if (r != null) {
            ctx.metrics.push(HydrationIds.NEXT_REMINDER, (r.followUpAt ?: 0L).toDouble(), now)
            return
        }
        val w = waiting
        if (w != null) {
            val next = plan.nextReminderAt
            if (config.adaptive && next != null && next <= now + UNCHANGED_MS) {
                ctx.metrics.push(HydrationIds.NEXT_REMINDER, w.deadline.toDouble(), now)
                return
            }
            cancelWaiting()
        }
        if (!heldBack || plan.nextReminderAt == null) setReason(plan.reason, now)
        schedule(plan, intake, now)
        ctx.metrics.push(HydrationIds.NEXT_REMINDER, (waiting?.deadline ?: plan.nextReminderAt ?: 0L).toDouble(), now)
    }

    private suspend fun schedule(plan: HydrationPlan, intakeMl: Double, now: Long) {
        val next = plan.nextReminderAt
        if (next == null) {
            cancelDue()
            if (scheduled != null || released != null) ctx.reminders.cancel(HydrationIds.REMINDER_KEY)
            scheduled = null
            released = null
            heldBack = false
            return
        }
        if (config.adaptive) return scheduleDecision(plan, intakeMl, next, now)
        cancelDue()
        val priority = if (plan.largeDeficit) Priority.HIGH else Priority.NORMAL
        val current = scheduled
        if (current != null && current.second == priority) {
            if (abs(current.first - next) < UNCHANGED_MS) return
            if (current.first <= now && next <= now) return
        }
        plannedReason = plan.reason
        ctx.reminders.schedule(firstRequest(next, priority, plan, intakeMl))
        scheduled = next to priority
    }

    /** Arms a timer until the plan's time and lets the policy decide once it is due (within one minute). */
    private suspend fun scheduleDecision(plan: HydrationPlan, intakeMl: Double, next: Long, now: Long) {
        if (released != null) {
            if (next <= now + UNCHANGED_MS) return
            ctx.reminders.cancel(HydrationIds.REMINDER_KEY)
            scheduled = null
            released = null
        }
        if (next <= now + UNCHANGED_MS) {
            cancelDue()
            decide(plan, intakeMl, now)
            return
        }
        val due = dueAt
        if (due != null && abs(due - next) < UNCHANGED_MS) return
        cancelDue()
        dueAt = next
        dueJob = ctx.scope.launch {
            ctx.clock.awaitUntil(next)
            dueJob = null
            dueAt = null
            recompute()
        }
    }

    private fun cancelDue() {
        dueJob?.cancel()
        dueJob = null
        dueAt = null
    }

    private fun cancelWaiting() {
        waitJob?.cancel()
        waitJob = null
        waiting = null
    }

    private suspend fun decide(plan: HydrationPlan, intakeMl: Double, now: Long) {
        val awakeEnd = todaysAwakeWindow(ctx.profile.value.awake, now, ctx.clock.zone).last + 1
        val maxWaitMs = config.maxWait.inWholeMilliseconds
        val arms = if (now + maxWaitMs <= awakeEnd) AdaptiveTiming.Arm.entries else listOf(AdaptiveTiming.Arm.NOW)
        val situation = situation()
        val pausedUntil = (ctx.storage.get(GUARD_UNTIL) as? JsonPrimitive)?.longOrNull
        val decision = if (pausedUntil != null && now < pausedUntil) {
            AdaptiveTiming.Decision(situation, AdaptiveTiming.Arm.NOW, emptyMap(), AdaptiveTiming.Mode.PAUSED)
        } else {
            AdaptiveTiming.decide(situation, timingOutcomes().map { it.second }, arms, ctx.random)
        }
        val timing = Timing(decision, now, now + if (decision.arm == AdaptiveTiming.Arm.WAIT) maxWaitMs else 0L)
        ctx.events.emit(
            HydrationIds.TIMING_DECISION,
            buildJsonObject {
                put("situation", situation.key)
                put("arm", decision.arm.name)
                put("period", AdaptiveTiming.period(now, ctx.clock.zone).name)
                decision.samples[AdaptiveTiming.Arm.NOW]?.let { put("sampleNow", it) }
                decision.samples[AdaptiveTiming.Arm.WAIT]?.let { put("sampleWait", it) }
                put("maxWaitMs", maxWaitMs)
                put("deadline", timing.deadline)
                put("mode", decision.mode.id)
            },
            at = now,
        )
        if (decision.arm == AdaptiveTiming.Arm.NOW) {
            release(timing, AdaptiveTiming.Moment.NOW, plan, intakeMl)
            return
        }
        waiting = timing
        setReason(ReminderReason.waitingFor(config.maxWait), now)
        waitJob = ctx.scope.launch {
            val moment = awaitMoment(timing.deadline)
            waitJob = null
            if (waiting !== timing) return@launch
            waiting = null
            val (p, ml) = latest ?: (plan to intakeMl)
            release(timing, moment, p, ml)
        }
    }

    private suspend fun release(timing: Timing, moment: AdaptiveTiming.Moment, plan: HydrationPlan, intakeMl: Double) {
        val now = ctx.clock.now()
        timing.moment = moment
        timing.releasedAt = now
        released = timing
        plannedReason = plan.reason
        val priority = if (plan.largeDeficit) Priority.HIGH else Priority.NORMAL
        setReason(plan.reason, now)
        ctx.metrics.push(HydrationIds.NEXT_REMINDER, now.toDouble(), now)
        ctx.reminders.schedule(firstRequest(now, priority, plan, intakeMl, timing))
        scheduled = now to priority
    }

    /** Waits for getting up or walking, the screen switched on or unlocked, or [deadline], whichever comes first. */
    private suspend fun awaitMoment(deadline: Long): AdaptiveTiming.Moment = coroutineScope {
        val result = CompletableDeferred<AdaptiveTiming.Moment>()
        val jobs = listOf(
            launch {
                var previous = ctx.data.posture().value.posture
                ctx.data.posture().map { it.posture }.distinctUntilChanged().first { p ->
                    val up = (previous == Posture.SEDENTARY && (p == Posture.STANDING || p == Posture.ACTIVE)) ||
                        (previous == Posture.STANDING && p == Posture.ACTIVE)
                    previous = p
                    up
                }
                result.complete(AdaptiveTiming.Moment.GOT_UP)
            },
            launch {
                var previous = ctx.data.state(HydrationIds.SCREEN).value.value
                ctx.data.state(HydrationIds.SCREEN).map { it.value }.distinctUntilChanged().first { v ->
                    val looked = (v == SCREEN_UNLOCKED && previous != SCREEN_UNLOCKED) || (v == SCREEN_ON && previous == SCREEN_OFF)
                    previous = v
                    looked
                }
                result.complete(AdaptiveTiming.Moment.SCREEN)
            },
            launch {
                ctx.clock.awaitUntil(deadline)
                result.complete(AdaptiveTiming.Moment.DEADLINE)
            },
        )
        result.await().also { jobs.forEach { it.cancel() } }
    }

    private fun situation(): AdaptiveTiming.Situation {
        val activity = when (ctx.data.posture().value.posture) {
            Posture.STANDING -> AdaptiveTiming.Activity.STANDING
            Posture.ACTIVE -> AdaptiveTiming.Activity.WALKING
            else -> AdaptiveTiming.Activity.SITTING
        }
        val screen = when (ctx.data.state(HydrationIds.SCREEN).value.value) {
            SCREEN_ON, SCREEN_UNLOCKED -> AdaptiveTiming.Screen.ON
            else -> AdaptiveTiming.Screen.OFF
        }
        return AdaptiveTiming.Situation(activity, screen)
    }

    private fun firstRequest(at: Long, priority: Priority, plan: HydrationPlan, intakeMl: Double, timing: Timing? = null): ReminderRequest {
        val drunk = intakeMl.roundToInt()
        val goal = plan.goalMl.roundToInt()
        val behind = plan.deficitMl.roundToInt()
        val minutes = config.standardInterval.inWholeMinutes
        val content = when (plan.reason) {
            ReminderReason.SMART_CATCH_UP -> ReminderContent(
                LocalizedText.of("Time to catch up on drinking", "Zeit, beim Trinken aufzuholen", "该补水了"),
                LocalizedText.of(
                    "You are about $behind ml behind your plan for today — have a large glass of water now.",
                    "Du liegst etwa $behind ml hinter deinem Plan für heute – trink jetzt ein großes Glas Wasser.",
                    "你比今天的计划落后约 $behind 毫升——现在喝一大杯水吧。",
                ),
            )
            ReminderReason.STANDARD_INTERVAL -> ReminderContent(
                LocalizedText.of("Time for a drink", "Zeit für ein Glas Wasser", "该喝水了"),
                LocalizedText.of("$minutes min since your last drink. $drunk of $goal ml today.", "$minutes Min. seit dem letzten Getränk. Heute $drunk von $goal ml.", "距上次喝水已 $minutes 分钟。今天已喝 $drunk / $goal 毫升。"),
            )
            ReminderReason.SMART_ACTIVE -> ReminderContent(
                LocalizedText.of("Time for a drink", "Zeit für ein Glas Wasser", "该喝水了"),
                LocalizedText.of(
                    "You were active in the last 30 min — a glass now. $drunk of $goal ml today.",
                    "Du warst in den letzten 30 Min. aktiv – jetzt ein Glas. Heute $drunk von $goal ml.",
                    "你在最近 30 分钟内有活动——现在喝一杯吧。今天已喝 $drunk / $goal 毫升。",
                ),
            )
            ReminderReason.SMART_MAX_GAP -> ReminderContent(
                LocalizedText.of("Time for a drink", "Zeit für ein Glas Wasser", "该喝水了"),
                LocalizedText.of("It has been a while since your last drink. $drunk of $goal ml today.", "Dein letztes Getränk ist eine Weile her. Heute $drunk von $goal ml.", "距上次喝水已有一段时间。今天已喝 $drunk / $goal 毫升。"),
            )
            else -> ReminderContent(
                LocalizedText.of("Time for a drink", "Zeit für ein Glas Wasser", "该喝水了"),
                LocalizedText.of("You have had $drunk of $goal ml today. A glass now keeps you on track.", "Heute $drunk von $goal ml getrunken. Ein Glas jetzt hält dich im Plan.", "今天已喝 $drunk / $goal 毫升。现在喝一杯就能跟上计划。"),
            )
        }
        return ReminderRequest(
            key = HydrationIds.REMINDER_KEY,
            category = HydrationIds.CATEGORY,
            priority = priority,
            trigger = Trigger.At(at),
            content = content,
            actions = listOf(logButton(), laterButton(), ignoreButton()),
            expiresAfter = HydrationDefaults.REMINDER_EXPIRY,
            context = mapOf(
                "deficitMl" to JsonPrimitive(behind),
                "intakeMl" to JsonPrimitive(drunk),
                "goalMl" to JsonPrimitive(goal),
                "mode" to JsonPrimitive(config.mode.name),
                "reason" to JsonPrimitive(plan.reason.name),
            ) + timingContext(timing),
        )
    }

    /** Returns the timing decision as context entries for the reminder outcome log. */
    private fun timingContext(t: Timing?): Map<String, JsonPrimitive> = if (t == null) emptyMap() else buildMap {
        put("timingSituation", JsonPrimitive(t.decision.situation.key))
        put("timingArm", JsonPrimitive(t.decision.arm.name))
        put("timingMode", JsonPrimitive(t.decision.mode.id))
        put("timingMoment", JsonPrimitive(t.moment.id))
        put("timingWaitedMs", JsonPrimitive(t.releasedAt - t.decidedAt))
        t.decision.samples.forEach { (arm, sample) -> put("timingSample_${arm.name}", JsonPrimitive((sample * 1_000).roundToInt() / 1_000.0)) }
    }

    private fun followUpRequest(at: Long) = ReminderRequest(
        key = HydrationIds.REMINDER_KEY,
        category = HydrationIds.CATEGORY,
        trigger = Trigger.At(at),
        content = ReminderContent(
            LocalizedText.of("Still time for a drink", "Immer noch Zeit für ein Glas", "还是该喝水了"),
            LocalizedText.of("No drink logged since the last reminder.", "Seit der letzten Erinnerung kein Getränk eingetragen.", "上次提醒后还没有记录喝水。"),
        ),
        actions = listOf(logButton(), ignoreButton()),
        expiresAfter = config.followUpVisible,
        context = mapOf("followUp" to JsonPrimitive(true), "mode" to JsonPrimitive(config.mode.name)),
    )

    private fun logButton() = ReminderAction.Invoke(
        HydrationIds.BUTTON_LOG, LocalizedText.of("Log ${config.glassMl} ml", "Eintragen (${config.glassMl} ml)", "记录 ${config.glassMl} 毫升"), HydrationIds.ACTION_INTAKE,
        buildJsonObject { put("ml", config.glassMl) },
    )

    private fun laterButton() = ReminderAction.Snooze(
        HydrationIds.BUTTON_LATER, LocalizedText.of("Later (${config.later.inWholeMinutes} min)", "Später (${config.later.inWholeMinutes} Min.)", "稍后（${config.later.inWholeMinutes} 分钟）"), config.later,
    )

    private fun ignoreButton() = ReminderAction.Acknowledge(HydrationIds.BUTTON_IGNORE, LocalizedText.of("Ignore", "Ignorieren", "忽略"))

    internal companion object {
        const val CAUSE_NO_RESPONSE = "no_response"
        const val CAUSE_LATER = "later"
        private const val UNCHANGED_MS = 60_000L
        private const val HISTORY_LIMIT = 5_000
        private const val GUARD_SINCE = "timing_guard_since"
        private const val GUARD_UNTIL = "timing_guard_until"
        private const val SCREEN_OFF = "OFF"
        private const val SCREEN_ON = "ON"
        private const val SCREEN_UNLOCKED = "UNLOCKED"
        private const val CORRECTABLE_MS = 62L * 86_400_000L
        private const val GOAL_LOOKBACK_MS = 62L * 86_400_000L

        /** Returns the awake occurrence that contains [now], else today's (upcoming or already over). */
        fun todaysAwakeWindow(window: DailyWindow, now: Long, zone: ZoneId): LongRange {
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            for (date in listOf(today.minusDays(1), today)) {
                val occurrence = window.occurrence(date, zone)
                if (now in occurrence) return occurrence
            }
            return window.occurrence(today, zone)
        }
    }
}

/** Self-registration: adding this module as a dependency of :app is enough for the host to discover the plugin. */
@Module
@InstallIn(SingletonComponent::class)
object HydrationPluginModule {
    @Provides
    @IntoSet
    fun provideHydrationPluginFactory(): PluginFactory = HydrationPluginFactory
}
