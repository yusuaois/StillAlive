package com.yusuaois.stillalive.feature.safety

import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginapi.ContactMessage
import com.yusuaois.stillalive.core.pluginapi.ContactResult
import com.yusuaois.stillalive.core.pluginapi.EscalationPlan
import com.yusuaois.stillalive.core.pluginapi.EscalationStep
import com.yusuaois.stillalive.core.pluginapi.ActionOrigin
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
import com.yusuaois.stillalive.core.pluginapi.StillAlivePlugin
import com.yusuaois.stillalive.core.pluginapi.Trigger
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import java.util.Locale

object SafetyPluginFactory : PluginFactory {
    override val manifest: PluginManifest = SafetyManifest.manifest
    override fun create(): StillAlivePlugin = SafetyPlugin()
}

/**
 * Measures the silence since the last sign of life during the usual active hours of the learned [Routine]; past the
 * threshold it asks "Are you OK?" and escalates to a full-screen alarm, then to the emergency contact. Any sign of
 * life, "I'm OK", dismissing the alarm, a pause or switching off ends the check.
 */
internal class SafetyPlugin : StillAlivePlugin {
    override val manifest: PluginManifest = SafetyManifest.manifest

    /** One running check; [since] is where the silence was counted from, [lastSign] the last real sign of life. */
    private class Episode(val startedAt: Long, val since: Long, val lastSign: Long, var step: Int = 1)

    private lateinit var ctx: PluginContext
    private var config = SafetyConfig()
    private var routine: Routine? = null
    private var lastSignal: Long? = null
    private var okAt: Long? = null
    private var watchedSince: Long? = null
    private var pauseUntil: Long? = null
    private var episode: Episode? = null
    private var status: SafetyStatus? = null
    private var threshold: Long? = null
    private var widgetsShown = false
    private var batteryWarned = false
    private var alertSent = false
    private var battery: Double? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    override suspend fun start(ctx: PluginContext) {
        this.ctx = ctx
        config = SafetySettings.config(ctx.settings.values.value)
        pauseUntil = (ctx.storage.get(PAUSE_UNTIL) as? JsonPrimitive)?.longOrNull
        batteryWarned = (ctx.storage.get(BATTERY_WARNED) as? JsonPrimitive)?.booleanOrNull == true
        lastSignal = ctx.data.query(MetricQuery(SafetyIds.LAST_SIGNAL_AT, TimeRange.Last(30.days), agg = Aggregation.LAST)).value?.toLong()
        restoreEpisode()
        alertSent = (ctx.data.query(MetricQuery(SafetyIds.ALERT_SINCE, TimeRange.Last(30.days), agg = Aggregation.LAST)).value ?: 0.0) > 0.0
        ctx.actions.handle(SafetyIds.ACTION_OK) { onOk(); ActionResult.Done }
        ctx.actions.handle(SafetyIds.ACTION_PAUSE, ::onPause)
        ctx.actions.handle(SafetyIds.ACTION_RESUME) { setPause(null, "RESUMED"); ActionResult.Done }
        ctx.actions.handle(EscalationPlan.ACTION, ::onEscalation)
        ctx.actions.handle(SafetyIds.ACTION_DEBUG_CHECK, ::onDebugCheck)
        ctx.scope.launch {
            ctx.settings.values.collect {
                val previous = config
                config = SafetySettings.config(it)
                if (previous.activeStart != config.activeStart || previous.activeEnd != config.activeEnd) routine = null
                if (previous.alertPlatform && !config.alertPlatform) clearPlatformAlert(ctx.clock.now())
                if (previous.enabled && !config.enabled) {
                    setBatteryWarned(false)
                    ctx.reminders.cancel(SafetyIds.BATTERY_KEY)
                }
                if (!previous.enabled && config.enabled) battery?.let { onBattery(it, ctx.clock.now()) }
                wake.trySend(Unit)
            }
        }
        ctx.scope.launch { ctx.data.pointFlow(SafetyIds.BATTERY).collect { onBattery(it.value, it.at) } }
        ctx.scope.launch { ctx.data.state(SafetyIds.CHARGING).collect { s -> if (s.value != null && s.value != "UNPLUGGED") onPluggedIn() } }
        ctx.scope.launch { ctx.data.pointFlow(SafetyIds.LAST_SIGNAL_AT).collect { onSignal(it.value.toLong()) } }
        ctx.scope.launch { ctx.data.state(SafetyIds.SENSING_STATUS).collect { wake.trySend(Unit) } }
        ctx.scope.launch { ctx.data.state(SafetyIds.PLACEMENT).collect { wake.trySend(Unit) } }
        ctx.scope.launch { ctx.reminders.outcomes().collect(::onOutcome) }
        ctx.scope.launch { ctx.clock.ticks(1.days).collect { routine = null; wake.trySend(Unit) } }
        ctx.scope.launch { ctx.clock.ticks(SafetyDefaults.TICK).collect { wake.trySend(Unit) } }
        ctx.scope.launch { for (signal in wake) evaluate() }
        wake.trySend(Unit)
    }

    private suspend fun onSignal(at: Long) {
        lastSignal = maxOf(lastSignal ?: at, at)
        if (episode != null) endCheck(CheckEnd.SIGNAL, at)
    }

    private suspend fun onOk() {
        val now = ctx.clock.now()
        okAt = now
        if (episode != null) endCheck(CheckEnd.IM_OK, now)
        wake.trySend(Unit)
    }

    private suspend fun onOutcome(outcome: ReminderOutcome) {
        if (outcome.key == SafetyIds.REMINDER_KEY && outcome.kind == ReminderOutcomeKind.DISMISSED && episode != null) onOk()
    }

    private suspend fun onPause(action: PluginAction): ActionResult {
        val now = ctx.clock.now()
        val reason = action.args["reason"]?.jsonPrimitive?.contentOrNull ?: "AWAY"
        val minutes = action.args["minutes"]?.jsonPrimitive?.intOrNull
        val untilText = action.args["until"]?.jsonPrimitive?.contentOrNull
        val until = when {
            minutes != null -> now + minutes * 60_000L
            untilText != null -> nextOccurrence(LocalTime.parse(untilText), now)
            else -> return ActionResult.Failed("minutes or until is missing")
        }
        setPause(until, reason)
        return ActionResult.Done
    }

    private suspend fun setPause(until: Long?, reason: String) {
        val now = ctx.clock.now()
        pauseUntil = until
        ctx.storage.set(PAUSE_UNTIL, until?.let(::JsonPrimitive))
        ctx.events.emit(
            SafetyIds.PAUSED,
            buildJsonObject {
                put("until", until ?: 0L)
                put("reason", reason)
            },
        )
        if (until != null && episode != null) endCheck(CheckEnd.PAUSED, now)
        watchedSince = null
        wake.trySend(Unit)
    }

    private fun nextOccurrence(time: LocalTime, now: Long): Long {
        val zone = ctx.clock.zone
        val local = Instant.ofEpochMilli(now).atZone(zone)
        var candidate = local.toLocalDate().atTime(time).atZone(zone)
        if (!candidate.isAfter(local)) candidate = candidate.plusDays(1)
        return candidate.toInstant().toEpochMilli()
    }

    /** Warns once per discharge at or below [SafetyDefaults.LOW_BATTERY], unplugged, while the check is on. */
    private suspend fun onBattery(level: Double, at: Long) {
        battery = level
        if (level >= SafetyDefaults.BATTERY_REARM && batteryWarned) setBatteryWarned(false)
        if (!config.enabled || batteryWarned || level > SafetyDefaults.LOW_BATTERY) return
        val charging = ctx.data.state(SafetyIds.CHARGING).value.value
        if (charging != null && charging != "UNPLUGGED") return
        setBatteryWarned(true)
        val percent = Math.round(level * 100)
        ctx.events.emit(SafetyIds.BATTERY_LOW, buildJsonObject { put("level", level) }, at = at)
        ctx.reminders.schedule(
            ReminderRequest(
                key = SafetyIds.BATTERY_KEY,
                category = SafetyIds.BATTERY_CATEGORY,
                priority = Priority.HIGH,
                content = ReminderContent(
                    LocalizedText.of("Battery at $percent % — please charge your phone", "Akku bei $percent % – bitte lade dein Handy", "电量 $percent%——请给手机充电"),
                    LocalizedText.of(
                        "When the battery is empty, the safety check cannot work. Nobody is notified about this.",
                        "Ist der Akku leer, kann der Sicherheitscheck nicht arbeiten. Darüber wird niemand benachrichtigt.",
                        "电量耗尽时安全确认无法工作。这件事不会通知任何人。",
                    ),
                ),
            ),
        )
    }

    private suspend fun onPluggedIn() {
        if (!batteryWarned) return
        setBatteryWarned(false)
        ctx.reminders.resolve(SafetyIds.BATTERY_KEY, "charging")
    }

    private suspend fun setBatteryWarned(value: Boolean) {
        batteryWarned = value
        ctx.storage.set(BATTERY_WARNED, JsonPrimitive(value))
    }

    private suspend fun evaluate() {
        val now = ctx.clock.now()
        val c = config
        updateWidgets(c.enabled)
        if (!c.enabled) {
            episode?.let { endCheck(CheckEnd.DISABLED, now) }
            watchedSince = null
            setStatus(SafetyStatus.OFF, now)
            return
        }
        if (!c.isSetUp) {
            episode?.let { endCheck(CheckEnd.DISABLED, now) }
            watchedSince = null
            setStatus(SafetyStatus.NOT_SET_UP, now)
            return
        }
        episode?.let {
            setStatus(stepStatus(it.step), now)
            return
        }
        val r = routine ?: learn(now).also { routine = it }
        pauseUntil?.let { if (it <= now) setPause(null, "RESUMED") }
        val zone = ctx.clock.zone
        val notWatching = when {
            pauseUntil?.let { it > now } == true -> SafetyStatus.PAUSED
            ctx.data.state(SafetyIds.SENSING_STATUS).value.value != "RUNNING" -> SafetyStatus.SENSING_OFF
            !r.isActive(now, zone) -> SafetyStatus.NOT_NOW
            else -> null
        }
        if (notWatching != null) {
            watchedSince = null
            setStatus(notWatching, now)
            return
        }
        val since = maxOf(watchedSince ?: now.also { watchedSince = it }, lastSignal ?: Long.MIN_VALUE, okAt ?: Long.MIN_VALUE)
        val offBody = isOffBody()
        val learned = r.threshold(now, zone, c.minThreshold.inWholeMilliseconds)
        val t = if (offBody) (learned * SafetyDefaults.OFF_BODY_FACTOR).toLong() else learned
        if (t != threshold) {
            threshold = t
            ctx.metrics.push(SafetyIds.THRESHOLD, t.toDouble(), now)
        }
        if (ctx.profile.value.dnd.any { it.activeUntil(now, zone) != null }) {
            setStatus(SafetyStatus.DO_NOT_DISTURB, now)
            return
        }
        setStatus(SafetyStatus.WATCHING, now)
        if (now - since >= t) startCheck(since, t, now, offBody)
    }

    private fun isOffBody(): Boolean = ctx.data.state(SafetyIds.PLACEMENT).value.value == "OFF_BODY"

    private suspend fun learn(now: Long): Routine {
        val signals = ctx.data.events(EventFilter(SafetyIds.SIGNAL_EVENT.value), TimeRange.Absolute(now - SafetyDefaults.LEARNING_WINDOW.inWholeMilliseconds - DAY_MS, now + 1), 50_000)
            .map { it.at }
        return Routine.learn(signals, now, ctx.clock.zone, config.activeStart, config.activeEnd)
    }

    /**
     * Starts the check at once with `stepMinutes` between the steps; accepted only from debug origin and while the check
     * is on and set up. The silence is still counted from the last sign of life.
     */
    private suspend fun onDebugCheck(action: PluginAction): ActionResult {
        if (action.origin != ActionOrigin.DEBUG) return ActionResult.Failed("test action: debug origin only")
        val c = config
        if (!c.enabled || !c.isSetUp) return ActionResult.Failed("the safety check is off or not set up")
        if (episode != null) return ActionResult.Done
        val step = (action.args["stepMinutes"]?.jsonPrimitive?.intOrNull ?: 1).coerceIn(1, 10).minutes
        val now = ctx.clock.now()
        val since = maxOf(lastSignal ?: now, okAt ?: Long.MIN_VALUE).coerceAtMost(now)
        startCheck(since, threshold ?: c.minThreshold.inWholeMilliseconds, now, isOffBody(), debugStep = step)
        return ActionResult.Done
    }

    private suspend fun startCheck(since: Long, thresholdMs: Long, now: Long, offBody: Boolean = false, debugStep: Duration? = null) {
        val e = Episode(now, since, lastSignal?.takeIf { it <= since } ?: since)
        episode = e
        saveEpisode(e)
        ctx.events.emit(
            SafetyIds.CHECK_STARTED,
            buildJsonObject {
                put("since", since)
                put("lastSign", e.lastSign)
                put("thresholdMs", thresholdMs)
                if (offBody) put("offBody", true)
                if (debugStep != null) put("debug", true)
            },
        )
        val time = hhmm(e.lastSign)
        ctx.log.info("check started: no sign since $time, threshold ${thresholdMs / 60_000} min${if (offBody) ", off the body" else ""}${if (debugStep != null) ", debug steps ${debugStep.inWholeMinutes} min" else ""}")
        ctx.reminders.schedule(
            ReminderRequest(
                key = SafetyIds.REMINDER_KEY,
                category = SafetyIds.CATEGORY,
                priority = Priority.CRITICAL,
                trigger = Trigger.Now,
                content = ReminderContent(
                    LocalizedText.of("Are you OK?", "Alles in Ordnung?", "你还好吗？"),
                    LocalizedText.of(
                        "No sign of activity on your phone since $time. Tap \"I'm OK\" so that nobody is alarmed.",
                        "Seit $time kein Lebenszeichen auf deinem Handy. Tippe auf „Mir geht's gut“, damit niemand alarmiert wird.",
                        "你的手机自 $time 起没有任何活动迹象。请点“我没事”，以免惊动别人。",
                    ),
                ),
                actions = listOf(ReminderAction.Invoke(SafetyIds.BUTTON_OK, LocalizedText.of("I'm OK", "Mir geht's gut", "我没事"), SafetyIds.ACTION_OK)),
                escalation = EscalationPlan(
                    listOf(
                        EscalationStep(debugStep ?: config.toFullScreen, EscalationStep.Kind.FULL_SCREEN),
                        EscalationStep(debugStep?.times(2) ?: (config.toFullScreen + config.toContact), EscalationStep.Kind.CONTACT),
                    ),
                ),
            ),
        )
        setStatus(SafetyStatus.CHECKING, now)
    }

    private suspend fun onEscalation(action: PluginAction): ActionResult {
        val e = episode ?: return ActionResult.Done
        val now = ctx.clock.now()
        val kind = action.args["kind"]?.jsonPrimitive?.contentOrNull
        e.step = if (kind == EscalationStep.Kind.CONTACT.name) 3 else 2
        saveEpisode(e)
        ctx.events.emit(
            SafetyIds.ESCALATED,
            buildJsonObject {
                put("step", e.step)
                put("lastSign", e.lastSign)
            },
        )
        ctx.log.info("check escalated to step ${e.step} (${if (e.step == 2) "alarm" else "contact"})")
        setStatus(stepStatus(e.step), now)
        if (e.step == 3) contact(e, now)
        return ActionResult.Done
    }

    /** Step 3: messages the emergency contact with only the time of the last sign; no location, no health data. */
    private suspend fun contact(e: Episode, now: Long) {
        val c = config
        val since = hhmm(e.lastSign)
        val text = LocalizedText.of(
            "StillAlive: no sign of activity on this phone since $since, and no answer to the check. Please check on me. " +
                "(Automatic message, not an emergency service.)",
            "StillAlive: Seit $since kein Lebenszeichen auf diesem Handy und keine Antwort auf die Nachfrage. Bitte schau nach mir. " +
                "(Automatische Nachricht, kein Notdienst.)",
            "StillAlive：这部手机自 $since 起没有任何活动迹象，也没有回应确认。请来看看我。（自动消息，不是急救服务。）",
        )
        val result: ContactResult? = if (c.demoMode) null else ctx.contacts.send(ContactMessage(c.contactName, c.contactPhone, text))
        ctx.log.info("contact step: ${if (result == null) "demo mode, nothing sent" else result.toString()}")
        ctx.events.emit(
            SafetyIds.CONTACT,
            buildJsonObject {
                put("demo", c.demoMode)
                put(
                    "result",
                    when (result) {
                        null -> "DEMO"
                        ContactResult.Sent -> "SENT"
                        is ContactResult.Unavailable -> "UNAVAILABLE"
                    },
                )
                (result as? ContactResult.Unavailable)?.let { put("reason", it.reason) }
                put("text", text.english)
            },
        )
        if (result != ContactResult.Sent) {
            val header = when {
                c.contactName.isBlank() && c.demoMode -> LocalizedText.of("Demo: SMS to your emergency contact", "Demo: SMS an deinen Notfallkontakt", "演示：发给紧急联系人的短信")
                c.contactName.isBlank() -> LocalizedText.of("Could not send the SMS to your emergency contact", "SMS an deinen Notfallkontakt konnte nicht gesendet werden", "无法向紧急联系人发送短信")
                c.demoMode -> LocalizedText.of("Demo: SMS to ${c.contactName}", "Demo: SMS an ${c.contactName}", "演示：发给 ${c.contactName} 的短信")
                else -> LocalizedText.of("Could not send the SMS to ${c.contactName}", "SMS an ${c.contactName} konnte nicht gesendet werden", "无法向 ${c.contactName} 发送短信")
            }
            ctx.reminders.schedule(
                ReminderRequest(
                    key = SafetyIds.INFO_KEY, category = SafetyIds.INFO_CATEGORY, priority = Priority.CRITICAL,
                    content = ReminderContent(header, text),
                ),
            )
        }
        if (c.alertPlatform) {
            ctx.metrics.push(SafetyIds.ALERT_SINCE, e.lastSign.toDouble(), now)
            alertSent = true
        }
    }

    private suspend fun endCheck(end: CheckEnd, at: Long) {
        val e = episode ?: return
        episode = null
        saveEpisode(null)
        if (end == CheckEnd.SIGNAL || end == CheckEnd.IM_OK) ctx.reminders.resolve(SafetyIds.REMINDER_KEY, end.id)
        else ctx.reminders.cancel(SafetyIds.REMINDER_KEY)
        ctx.events.emit(
            SafetyIds.CHECK_ENDED,
            buildJsonObject {
                put("reason", end.id)
                put("step", e.step)
                put("durationMs", at - e.startedAt)
            },
        )
        ctx.log.info("check ended: ${end.id} at step ${e.step} after ${(at - e.startedAt) / 1000} s")
        if (e.step == 3) clearPlatformAlert(at)
        watchedSince = at
        wake.trySend(Unit)
    }

    private suspend fun clearPlatformAlert(at: Long) {
        if (!alertSent) return
        alertSent = false
        ctx.metrics.push(SafetyIds.ALERT_SINCE, 0.0, at)
    }

    private fun stepStatus(step: Int) = when (step) {
        1 -> SafetyStatus.CHECKING
        2 -> SafetyStatus.ALERTING
        else -> SafetyStatus.CONTACTED
    }

    private suspend fun saveEpisode(e: Episode?) {
        ctx.storage.set(
            EPISODE,
            e?.let {
                buildJsonObject {
                    put("startedAt", it.startedAt)
                    put("since", it.since)
                    put("lastSign", it.lastSign)
                    put("step", it.step)
                }
            },
        )
    }

    /** Restores the stored episode after a restart; the reminder engine still holds the check and its escalation. */
    private suspend fun restoreEpisode() {
        val stored = ctx.storage.get(EPISODE) as? JsonObject ?: return
        val startedAt = stored["startedAt"]?.jsonPrimitive?.longOrNull ?: return
        val since = stored["since"]?.jsonPrimitive?.longOrNull ?: return
        episode = Episode(startedAt, since, stored["lastSign"]?.jsonPrimitive?.longOrNull ?: since, stored["step"]?.jsonPrimitive?.intOrNull ?: 1)
    }

    private suspend fun setStatus(value: SafetyStatus, at: Long) {
        if (status == value) return
        status = value
        ctx.states.set(SafetyIds.STATUS, value.name, at)
    }

    private suspend fun updateWidgets(on: Boolean) {
        if (on == widgetsShown) return
        widgetsShown = on
        if (on) {
            ctx.widgets.upsert(SafetyManifest.statusWidget)
            ctx.widgets.upsert(SafetyManifest.pauseWidget)
        } else {
            ctx.widgets.remove(SafetyManifest.statusWidget.id)
            ctx.widgets.remove(SafetyManifest.pauseWidget.id)
        }
    }

    private fun hhmm(at: Long): String = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).withZone(ctx.clock.zone).format(Instant.ofEpochMilli(at))

    private companion object {
        const val PAUSE_UNTIL = "pause_until"
        const val EPISODE = "episode"
        const val BATTERY_WARNED = "battery_warned"
        const val DAY_MS = 86_400_000L
    }
}

/** Self-registration: adding this module as a dependency of :app is enough for the host to discover the plugin. */
@Module
@InstallIn(SingletonComponent::class)
object SafetyPluginModule {
    @Provides
    @IntoSet
    fun provideSafetyPluginFactory(): PluginFactory = SafetyPluginFactory
}
