package com.yusuaois.stillalive.core.notify

import com.yusuaois.stillalive.core.datahub.DataHub
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.time.Clock
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginapi.EscalationPlan
import com.yusuaois.stillalive.core.pluginapi.EscalationStep
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.pluginapi.ReminderAction
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import com.yusuaois.stillalive.core.pluginapi.ReminderContent
import com.yusuaois.stillalive.core.pluginapi.ReminderOutcome
import com.yusuaois.stillalive.core.pluginapi.ReminderOutcomeKind
import com.yusuaois.stillalive.core.pluginapi.ReminderRequest
import com.yusuaois.stillalive.core.pluginapi.Trigger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import kotlin.math.abs

/** A reminder as shown on the debug page. */
data class ReminderView(val id: String, val plugin: PluginId, val key: String, val category: String, val state: String, val at: Long)

/**
 * The single path for all notifications: dedupe by key, policy chain, merging, delivery, user actions, expiry,
 * escalation and auto-resolve, each logged as a `core.reminder.<outcome>` event with a context snapshot. State changes
 * run under one mutex, waits use the injected [Clock], and tracked reminders persist in a [PendingReminderStore].
 */
class ReminderEngine(
    private val clock: Clock,
    private val hub: DataHub,
    private val presenter: NotificationPresenter,
    private val settings: () -> ReminderPolicySettings,
    private val categories: (String) -> ReminderCategory?,
    private val actionRouter: suspend (PluginId, PluginAction) -> ActionResult,
    private val realm: String,
    private val idGenerator: () -> String,
    private val policy: ReminderPolicy = PolicyChain.standard(),
    private val store: PendingReminderStore = InMemoryPendingReminderStore(),
    private val wakeup: WakeupScheduler = NoWakeup,
    private val subText: LocalizedText? = null,
) {
    private class Pending(val id: String, val plugin: PluginId, val request: ReminderRequest, val requestedAt: Long, var dueAt: Long) {
        fun toDue() = DueReminder(id, plugin, request, requestedAt, dueAt)
        fun persisted() = PersistedReminder(id, plugin, request, requestedAt, dueAt)
    }

    private class Shown(
        val id: String,
        val plugin: PluginId,
        val request: ReminderRequest,
        val requestedAt: Long,
        val dueAt: Long,
        val shownAt: Long,
        val notificationId: Int,
        var visible: Boolean,
        var escalated: Int = 0,
    ) {
        val expiresAt: Long? = request.expiresAfter?.let { shownAt + it.inWholeMilliseconds }
        val nextEscalationAt: Long? get() = request.escalation?.steps?.getOrNull(escalated)?.let { shownAt + it.after.inWholeMilliseconds }
        fun persisted() = PersistedReminder(id, plugin, request, requestedAt, dueAt, shownAt, notificationId, visible, escalated)
    }

    private data class Key(val plugin: PluginId, val key: String)

    private val mutex = Mutex()
    private val pending = LinkedHashMap<Key, Pending>()
    private val shown = LinkedHashMap<Key, Shown>()
    private val fired = ArrayDeque<Pair<Long, String>>() // (time, category) within the last hour
    private val escalationRoutes = mutableListOf<Pair<PluginId, PluginAction>>()
    private var lastFiredAt: Long? = null
    private var lastWakeup: Long? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val outcomeFlow = MutableSharedFlow<Pair<PluginId, ReminderOutcome>>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val activeState = MutableStateFlow<List<ReminderView>>(emptyList())

    val active: StateFlow<List<ReminderView>> = activeState.asStateFlow()

    fun outcomes(plugin: PluginId): Flow<ReminderOutcome> = outcomeFlow.filter { it.first == plugin }.map { it.second }

    /**
     * Restores the reminders of the [store] and the rate-limit history from the outcome log. Call once before [start];
     * due reminders are then handled by the loop (late delivery, or `expired` with reason `missed` if stale).
     */
    suspend fun restore() = mutex.withLock {
        for (r in store.loadAll()) {
            val k = Key(r.plugin, r.request.key)
            if (r.shownAt != null && r.notificationId != null) {
                shown[k] = Shown(r.id, r.plugin, r.request, r.requestedAt, r.dueAt, r.shownAt, r.notificationId, r.visible, r.escalated)
            } else {
                pending[k] = Pending(r.id, r.plugin, r.request, r.requestedAt, r.dueAt)
            }
        }
        val now = clock.now()
        hub.events(EventFilter("core.reminder.fired"), TimeRange.Absolute(now - HOUR_MS, now + 1), 1_000).forEach { e ->
            val category = (e.payload["category"] as? JsonPrimitive)?.content ?: return@forEach
            fired.addLast(e.at to category)
            lastFiredAt = maxOf(lastFiredAt ?: e.at, e.at)
        }
        publishActive()
    }

    /** Starts the scheduler loop in [scope] (one per session). */
    fun start(scope: CoroutineScope): Job = scope.launch {
        while (isActive) {
            val next = mutex.withLock { processDue() }
            val routes = mutex.withLock { escalationRoutes.toList().also { escalationRoutes.clear() } }
            routes.forEach { (plugin, action) -> actionRouter(plugin, action) }
            if (next != lastWakeup) {
                lastWakeup = next
                wakeup.scheduleFallbackWakeup(next)
            }
            if (next == null) {
                wake.receive()
            } else {
                coroutineScope {
                    val timer = async { clock.awaitUntil(next) }
                    select<Unit> {
                        timer.onAwait { }
                        wake.onReceive { }
                    }
                    timer.cancel()
                }
            }
        }
    }

    suspend fun schedule(plugin: PluginId, request: ReminderRequest) {
        requireNotNull(categories(request.category)) { "Unknown reminder category ${request.category}" }
        mutex.withLock {
            val now = clock.now()
            val dueAt = when (val t = request.trigger) {
                Trigger.Now -> now
                is Trigger.At -> t.epochMs
            }
            val k = Key(plugin, request.key)
            val id = pending[k]?.id ?: idGenerator()
            putPending(k, Pending(id, plugin, request, dueAt, dueAt))
            record(ReminderOutcomeKind.SCHEDULED, id, plugin, request, dueAt, now)
            publishActive()
        }
        wake.trySend(Unit)
    }

    suspend fun cancel(plugin: PluginId, key: String) = mutex.withLock {
        val k = Key(plugin, key)
        val now = clock.now()
        removePending(k)?.let { record(ReminderOutcomeKind.CANCELLED, it.id, plugin, it.request, it.dueAt, now, reason = "cancelled") }
        removeShown(k)?.let { s ->
            record(ReminderOutcomeKind.CANCELLED, s.id, plugin, s.request, s.dueAt, now, reason = "cancelled", latencyMs = now - s.shownAt)
            removeNotificationIfUnused(s)
        }
        publishActive()
    }

    /** Cancels everything of [plugin] (plugin failed, disabled or stopped). */
    suspend fun cancelAll(plugin: PluginId) {
        val keys = mutex.withLock { (pending.keys + shown.keys).filter { it.plugin == plugin }.map { it.key }.distinct() }
        keys.forEach { cancel(plugin, it) }
    }

    /** The plugin's condition no longer applies: removes the notification and records auto_resolved with latency. */
    suspend fun resolve(plugin: PluginId, key: String, reason: String?) = mutex.withLock {
        val k = Key(plugin, key)
        val now = clock.now()
        removePending(k)?.let { record(ReminderOutcomeKind.CANCELLED, it.id, plugin, it.request, it.dueAt, now, reason = reason ?: "resolved") }
        removeShown(k)?.let { s ->
            record(ReminderOutcomeKind.AUTO_RESOLVED, s.id, plugin, s.request, s.dueAt, now, reason = reason, latencyMs = now - s.shownAt)
            removeNotificationIfUnused(s)
        }
        publishActive()
    }

    /**
     * A notification button ([actionId]) or the swipe-away (`actionId == null`). Unknown ids (e.g. a notification of a
     * realm that is no longer active) are ignored; returns false then, so the caller only removes the notification.
     */
    suspend fun onUserAction(reminderId: String, actionId: String?, simulated: Boolean = false): Boolean {
        var route: Pair<PluginId, PluginAction>? = null
        val known = mutex.withLock {
            val now = clock.now()
            val entry = shown.entries.firstOrNull { it.value.id == reminderId } ?: return@withLock false
            val s = entry.value
            if (actionId == null) {
                shown.entries.filter { it.value.notificationId == s.notificationId }.map { it.key }.forEach { k ->
                    val member = removeShown(k) ?: return@forEach
                    record(ReminderOutcomeKind.DISMISSED, member.id, member.plugin, member.request, member.dueAt, now, latencyMs = now - member.shownAt, simulated = simulated)
                }
            } else {
                val action = s.request.actions.firstOrNull { it.id == actionId } ?: return@withLock false
                val members = shown.entries.filter { it.value.notificationId == s.notificationId && it.value.visible }.map { it.key to it.value }
                presenter.cancel(s.notificationId)
                if (members.size > 1 && action !is ReminderAction.Invoke) {
                    val ids = members.map { it.second.id }
                    for ((mk, m) in members) {
                        val own = m.request.actions.firstOrNull { it::class == action::class }
                        if (own == null) {
                            m.visible = false
                            store.put(m.persisted())
                            continue
                        }
                        record(
                            ReminderOutcomeKind.ACTION, m.id, m.plugin, m.request, m.dueAt, now, actionId = own.id, latencyMs = now - m.shownAt,
                            mergedWith = ids - m.id, reason = if (m === s) null else "merged", simulated = simulated,
                        )
                        removeShown(mk)
                        if (own is ReminderAction.Snooze) snooze(mk, m, own, now)
                    }
                } else {
                    record(ReminderOutcomeKind.ACTION, s.id, s.plugin, s.request, s.dueAt, now, actionId = actionId, latencyMs = now - s.shownAt, simulated = simulated)
                    removeShown(entry.key)
                    shown.values.filter { it.notificationId == s.notificationId }.forEach { other ->
                        other.visible = false
                        store.put(other.persisted())
                    }
                    when (action) {
                        is ReminderAction.Snooze -> snooze(entry.key, s, action, now)
                        is ReminderAction.Acknowledge -> Unit
                        is ReminderAction.Invoke -> route = s.plugin to PluginAction(
                            action.actionName, action.args, if (simulated) ActionOrigin.SIMULATED else ActionOrigin.NOTIFICATION, s.id,
                        )
                    }
                }
            }
            publishActive()
            true
        }
        route?.let { (plugin, pluginAction) -> actionRouter(plugin, pluginAction) }
        wake.trySend(Unit)
        return known
    }

    /**
     * Session end (realm switch): removes the realm's visible notifications and records them as cancelled with
     * [reason]. Pending reminders stay in the store (LIVE resumes them later).
     */
    suspend fun shutdown(reason: String) = mutex.withLock {
        val now = clock.now()
        shown.keys.toList().forEach { k ->
            val s = removeShown(k) ?: return@forEach
            record(ReminderOutcomeKind.CANCELLED, s.id, s.plugin, s.request, s.dueAt, now, reason = reason, latencyMs = now - s.shownAt)
            presenter.cancel(s.notificationId)
        }
        publishActive()
    }

    private suspend fun processDue(): Long? {
        val now = clock.now()
        shown.entries.filter { it.value.expiresAt?.let { e -> e <= now } == true }.map { it.key }.forEach { k ->
            val s = removeShown(k) ?: return@forEach
            record(ReminderOutcomeKind.EXPIRED, s.id, s.plugin, s.request, s.dueAt, now, latencyMs = now - s.shownAt)
            removeNotificationIfUnused(s)
        }
        shown.values.filter { s -> s.visible && s.nextEscalationAt?.let { it <= now } == true }.forEach { s -> escalate(s, now) }
        while (fired.isNotEmpty() && fired.first().first <= now - HOUR_MS) fired.removeFirst()
        val due = pending.entries.filter { it.value.dueAt <= now }
            .sortedWith(compareByDescending<Map.Entry<Key, Pending>> { it.value.request.priority }.thenBy { it.value.dueAt })
            .map { it.key to it.value }
        for ((k, p) in due) {
            if (pending[k] !== p) continue
            val candidate = p.toDue()
            val stale = candidate.staleAt
            if (stale != null && now >= stale && p.request.priority != Priority.CRITICAL) {
                removePending(k)
                record(ReminderOutcomeKind.EXPIRED, p.id, p.plugin, p.request, p.dueAt, now, reason = "missed")
                continue
            }
            val ctx = PolicyContext(now, clock.zone, settings(), lastFiredAt, fired.groupBy({ it.second }, { it.first }))
            when (val decision = policy.evaluate(candidate, ctx)) {
                PolicyDecision.Deliver -> deliver(k, p, now)
                is PolicyDecision.DeferUntil -> {
                    p.dueAt = maxOf(decision.at, now + 1)
                    store.put(p.persisted())
                    record(ReminderOutcomeKind.DEFERRED, p.id, p.plugin, p.request, p.dueAt, now, reason = decision.reason, deferredUntil = p.dueAt)
                }
                is PolicyDecision.Suppress -> {
                    removePending(k)
                    record(ReminderOutcomeKind.SUPPRESSED, p.id, p.plugin, p.request, p.dueAt, now, reason = decision.reason)
                }
            }
        }
        publishActive()
        val nextDue = pending.values.minOfOrNull { it.dueAt }
        val nextExpiry = shown.values.mapNotNull { it.expiresAt }.minOrNull()
        val nextEscalation = shown.values.filter { it.visible }.mapNotNull { it.nextEscalationAt }.minOrNull()
        return listOfNotNull(nextDue, nextExpiry, nextEscalation).minOrNull()
    }

    private suspend fun deliver(k: Key, primary: Pending, now: Long) {
        val group = mutableListOf(k to primary)
        if (primary.request.priority != Priority.CRITICAL) {
            val horizon = now + settings().mergeWindowMs
            pending.entries.filter { (ok, o) ->
                ok != k && o.dueAt <= horizon && o.request.priority != Priority.CRITICAL &&
                    o.request.category != primary.request.category && group.none { it.second.request.category == o.request.category }
            }.forEach { group += it.key to it.value }
        }
        group.forEach { (gk, _) -> removePending(gk) }
        val ids = group.map { it.second.id }
        val notificationId = notificationIdFor(k)
        group.forEach { (gk, _) ->
            removeShown(gk)?.let { old ->
                record(ReminderOutcomeKind.EXPIRED, old.id, old.plugin, old.request, old.dueAt, now, reason = "superseded", latencyMs = now - old.shownAt)
            }
        }
        group.forEach { (_, p) ->
            record(ReminderOutcomeKind.FIRED, p.id, p.plugin, p.request, p.dueAt, now, mergedWith = ids - p.id)
            fired.addLast(now to p.request.category)
        }
        lastFiredAt = now
        val content = mergedContent(group.map { it.second })
        val category = categories(primary.request.category)
        val result = presenter.show(
            PresentedNotification(
                notificationId = notificationId,
                channel = category?.channel ?: primary.request.category,
                priority = group.maxOf { it.second.request.priority },
                title = content.title,
                body = content.body,
                actions = presentedActions(group.map { it.second }),
                reminderIds = ids,
                realm = realm,
                subText = subText,
            ),
        )
        group.forEach { (gk, p) ->
            when (result) {
                DeliveryResult.Shown -> {
                    putShown(gk, Shown(p.id, p.plugin, p.request, p.requestedAt, p.dueAt, now, notificationId, visible = true))
                    record(ReminderOutcomeKind.SHOWN, p.id, p.plugin, p.request, p.dueAt, now, mergedWith = ids - p.id)
                }
                is DeliveryResult.Blocked -> record(ReminderOutcomeKind.BLOCKED, p.id, p.plugin, p.request, p.dueAt, now, reason = result.reason)
            }
        }
    }

    /** Carries out the next escalation step of [s]: re-show (full screen) and route it to the plugin. */
    private suspend fun escalate(s: Shown, now: Long) {
        val index = s.escalated
        val step = s.request.escalation?.steps?.getOrNull(index) ?: return
        s.escalated = index + 1
        store.put(s.persisted())
        if (step.kind != EscalationStep.Kind.CONTACT) {
            val category = categories(s.request.category)
            presenter.show(
                PresentedNotification(
                    notificationId = s.notificationId, channel = category?.channel ?: s.request.category, priority = s.request.priority,
                    title = s.request.content.title, body = s.request.content.body,
                    actions = s.request.actions.map { PresentedAction(s.id, it.id, it.label) }, reminderIds = listOf(s.id),
                    realm = realm, subText = subText, fullScreen = step.kind == EscalationStep.Kind.FULL_SCREEN,
                ),
            )
        }
        record(ReminderOutcomeKind.ESCALATED, s.id, s.plugin, s.request, s.dueAt, now, reason = step.kind.name, latencyMs = now - s.shownAt)
        escalationRoutes += s.plugin to PluginAction(
            EscalationPlan.ACTION,
            buildJsonObject {
                put("step", index + 1)
                put("kind", step.kind.name)
            },
            ActionOrigin.NOTIFICATION, s.id,
        )
    }

    private suspend fun snooze(k: Key, s: Shown, action: ReminderAction.Snooze, now: Long) {
        val at = now + action.duration.inWholeMilliseconds
        val again = Pending(idGenerator(), s.plugin, s.request.copy(trigger = Trigger.At(at)), at, at)
        putPending(k, again)
        record(ReminderOutcomeKind.SCHEDULED, again.id, s.plugin, again.request, at, now, reason = "snoozed")
    }

    /**
     * The buttons of a notification. Merged: the first member's `Invoke`, plus Later if every member can be snoozed and
     * Ignore if every member can be acknowledged; all buttons carry the id of the member that owns the main action.
     */
    private fun presentedActions(members: List<Pending>): List<PresentedAction> {
        if (members.size == 1) return members.single().let { p -> p.request.actions.map { PresentedAction(p.id, it.id, it.label) } }
        val owner = members.firstOrNull { m -> m.request.actions.any { it is ReminderAction.Invoke } } ?: members.first()
        val result = mutableListOf<PresentedAction>()
        owner.request.actions.firstOrNull { it is ReminderAction.Invoke }?.let { result += PresentedAction(owner.id, it.id, it.label) }
        val snoozes = members.mapNotNull { m -> m.request.actions.filterIsInstance<ReminderAction.Snooze>().firstOrNull() }
        if (snoozes.size == members.size) {
            val own = snoozes[members.indexOf(owner)]
            val sameDuration = snoozes.map { it.duration }.distinct().size == 1
            result += PresentedAction(owner.id, own.id, if (sameDuration) own.label else LocalizedText.of("Later", "Später", "稍后"))
        }
        val acks = members.mapNotNull { m -> m.request.actions.filterIsInstance<ReminderAction.Acknowledge>().firstOrNull() }
        if (acks.size == members.size) acks[members.indexOf(owner)].let { result += PresentedAction(owner.id, it.id, it.label) }
        return result
    }

    private fun mergedContent(members: List<Pending>): ReminderContent {
        if (members.size == 1) return members.single().request.content
        val primary = members.first().request
        members.drop(1).forEach { other ->
            primary.content.mergeHint[other.request.category]?.let { return it }
            other.request.content.mergeHint[primary.category]?.let { return it }
        }
        return ReminderContent(
            title = LocalizedText.of("${members.size} reminders", "${members.size} Erinnerungen", "${members.size} 条提醒"),
            body = LocalizedText(LocalizedText.LANGUAGES.associateWith { language -> members.joinToString(" · ") { it.request.content.title.resolve(language) } }),
        )
    }

    private suspend fun putPending(k: Key, p: Pending) {
        pending[k] = p
        store.put(p.persisted())
    }

    private suspend fun removePending(k: Key): Pending? = pending.remove(k)?.also { store.remove(it.id) }

    private suspend fun putShown(k: Key, s: Shown) {
        shown[k] = s
        store.put(s.persisted())
    }

    private suspend fun removeShown(k: Key): Shown? = shown.remove(k)?.also { store.remove(it.id) }

    private suspend fun removeNotificationIfUnused(removed: Shown) {
        if (shown.values.none { it.notificationId == removed.notificationId && it.visible }) presenter.cancel(removed.notificationId)
    }

    private fun notificationIdFor(k: Key): Int = 1_000 + abs("${k.plugin.value}:${k.key}".hashCode() % 1_000_000)

    private fun publishActive() {
        activeState.value = pending.map { (k, p) -> ReminderView(p.id, k.plugin, k.key, p.request.category, "scheduled", p.dueAt) } +
            shown.map { (k, s) -> ReminderView(s.id, k.plugin, k.key, s.request.category, if (s.visible) "shown" else "shown (hidden)", s.shownAt) }
    }

    private suspend fun record(
        kind: ReminderOutcomeKind,
        reminderId: String,
        plugin: PluginId,
        request: ReminderRequest,
        dueAt: Long,
        now: Long,
        reason: String? = null,
        deferredUntil: Long? = null,
        actionId: String? = null,
        latencyMs: Long? = null,
        mergedWith: List<String> = emptyList(),
        simulated: Boolean = false,
    ) {
        val payload = buildJsonObject {
            put("reminderId", reminderId)
            put("key", request.key)
            put("pluginId", plugin.value)
            put("category", request.category)
            put("priority", request.priority.name)
            put("dueAt", dueAt)
            if (mergedWith.isNotEmpty()) put("mergedWith", JsonArray(mergedWith.map(::JsonPrimitive)))
            reason?.let { put("reason", it) }
            deferredUntil?.let { put("deferredUntil", it) }
            actionId?.let { put("actionId", it) }
            latencyMs?.let { put("latencyMs", it) }
            put("simulated", simulated)
            put("context", contextSnapshot(now, request))
        }
        hub.appendEvent(Event(type = EventType("core.reminder.${kind.eventName}"), at = now, source = PluginId.CORE, payload = payload))
        outcomeFlow.tryEmit(plugin to ReminderOutcome(reminderId, request.key, kind, now, actionId, latencyMs))
    }

    /** The context recorded with every outcome: local time, posture, screen, charging and recent reminder load. */
    private fun contextSnapshot(now: Long, request: ReminderRequest): JsonObject {
        val local = Instant.ofEpochMilli(now).atZone(clock.zone)
        val posture = hub.posture().value
        val lastHour = fired.count { it.first > now - HOUR_MS }
        return buildJsonObject {
            put("localTime", "%02d:%02d".format(local.hour, local.minute))
            put("minuteOfDay", local.hour * 60 + local.minute)
            put("dayOfWeek", local.dayOfWeek.value)
            put("posture", posture.posture.name)
            put("postureDurationMs", maxOf(0, now - posture.since))
            put("postureConfidence", posture.confidence)
            put("screen", hub.state(SCREEN).value.value ?: "UNKNOWN")
            put("charging", hub.state(CHARGING).value.value ?: "UNKNOWN")
            put("remindersLastHour", lastHour)
            lastFiredAt?.let { put("msSinceLastReminder", now - it) }
            put("realm", realm)
            put("extras", JsonObject(request.context))
        }
    }

    private companion object {
        const val HOUR_MS = 3_600_000L
        val SCREEN = StateId("core.device.screen")
        val CHARGING = StateId("core.device.charging")
    }
}
