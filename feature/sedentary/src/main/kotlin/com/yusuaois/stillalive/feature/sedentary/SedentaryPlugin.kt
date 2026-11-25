package com.yusuaois.stillalive.feature.sedentary

import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.data.StateSnapshot
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.PluginContext
import com.yusuaois.stillalive.core.pluginapi.PluginFactory
import com.yusuaois.stillalive.core.pluginapi.PluginManifest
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import kotlin.time.Duration.Companion.days

object SedentaryPluginFactory : PluginFactory {
    override val manifest: PluginManifest = SedentaryManifest.manifest
    override fun create(): StillAlivePlugin = SedentaryPlugin()
}

/**
 * Tracks sitting bouts from `core.activity.posture` and schedules the stand-up reminder at bout start + threshold,
 * then every `repeatAfter`, inside the work hours. A break resolves it; a break within 5 min of a shown reminder
 * emits `sedentary.reminder_complied`.
 */
internal class SedentaryPlugin : StillAlivePlugin {
    override val manifest: PluginManifest = SedentaryManifest.manifest

    private lateinit var ctx: PluginContext
    private var config = SedentaryConfig()
    private val tracker = BoutTracker(config)
    private var deadlineJob: Job? = null

    private var lastShown: Pair<String, Long>? = null
    private var lastFiredAt: Long? = null

    override suspend fun start(ctx: PluginContext) {
        this.ctx = ctx
        applySettings(ctx.settings.values.value)
        ctx.scope.launch { ctx.settings.values.collect { if (SedentarySettings.config(it) != config) onSettings(it) } }
        ctx.scope.launch { ctx.reminders.outcomes().collect(::onOutcome) }
        ctx.scope.launch { ctx.data.state(SedentaryIds.POSTURE).collect(::onPosture) }
        ctx.scope.launch { ctx.clock.ticks(1.days).collect { ctx.metrics.push(SedentaryIds.THRESHOLD, config.threshold.inWholeMilliseconds.toDouble(), at = it) } }
    }

    private suspend fun applySettings(values: SettingsValues) {
        config = SedentarySettings.config(values)
        tracker.config = config
        ctx.metrics.push(SedentaryIds.THRESHOLD, config.threshold.inWholeMilliseconds.toDouble())
    }

    private suspend fun onSettings(values: SettingsValues) {
        applySettings(values)
        val start = tracker.currentBoutStart ?: return rearm()
        plan(lastFiredAt?.let { it + config.repeatAfter.inWholeMilliseconds } ?: (start + config.threshold.inWholeMilliseconds))
        rearm()
    }

    private suspend fun onPosture(snapshot: StateSnapshot) {
        val posture = snapshot.value?.let { value -> Posture.entries.firstOrNull { it.name == value } }
        handle(tracker.onPosture(posture, snapshot.since ?: ctx.clock.now()))
        rearm()
    }

    private fun rearm() {
        deadlineJob?.cancel()
        val deadline = tracker.nextDeadline() ?: return
        deadlineJob = ctx.scope.launch {
            ctx.clock.awaitUntil(deadline)
            deadlineJob = null
            handle(tracker.advance(ctx.clock.now()))
            rearm()
        }
    }

    private suspend fun handle(events: List<BoutEvent>) {
        for (event in events) {
            when (event) {
                is BoutEvent.Started -> {
                    ctx.states.set(SedentaryIds.BOUT, "BOUT", event.start)
                    ctx.events.emit(SedentaryIds.BOUT_STARTED, buildJsonObject { put("boutStart", event.start) }, at = event.start)
                    lastShown = null
                    lastFiredAt = null
                    plan(event.start + config.threshold.inWholeMilliseconds)
                }
                is BoutEvent.Ended -> {
                    ctx.states.set(SedentaryIds.BOUT, null, event.end)
                    if (event.isBreak) {
                        ctx.events.emit(
                            SedentaryIds.BREAK,
                            buildJsonObject {
                                put("boutStart", event.start)
                                put("boutDurationMs", event.end - event.start)
                                put("breakStart", event.end)
                            },
                            at = event.end,
                        )
                        lastShown?.let { (reminderId, shownAt) ->
                            val latency = event.end - shownAt
                            if (latency in 0..SedentaryDefaults.COMPLIANCE_WINDOW.inWholeMilliseconds) {
                                ctx.events.emit(
                                    SedentaryIds.COMPLIED,
                                    buildJsonObject {
                                        put("reminderId", reminderId)
                                        put("latencyMs", latency)
                                    },
                                    at = event.end,
                                )
                            }
                        }
                    }
                    ctx.reminders.resolve(SedentaryIds.REMINDER_KEY, if (event.isBreak) "break_detected" else "posture_unknown")
                    lastShown = null
                    lastFiredAt = null
                }
            }
        }
    }

    private suspend fun onOutcome(outcome: ReminderOutcome) {
        if (outcome.key != SedentaryIds.REMINDER_KEY) return
        when (outcome.kind) {
            ReminderOutcomeKind.FIRED -> {
                lastFiredAt = outcome.at
                if (tracker.currentBoutStart != null) plan(outcome.at + config.repeatAfter.inWholeMilliseconds)
            }
            ReminderOutcomeKind.SHOWN -> lastShown = outcome.reminderId to outcome.at
            else -> Unit
        }
    }

    /** Schedules the bout reminder at [due], moved into the work hours; cancels it when no work hours remain today. */
    private suspend fun plan(due: Long) {
        val start = tracker.currentBoutStart ?: return
        val at = insideWorkHours(due)
        if (at == null) {
            ctx.reminders.cancel(SedentaryIds.REMINDER_KEY)
            return
        }
        val sittingMinutes = (at - start) / 60_000
        ctx.reminders.schedule(
            ReminderRequest(
                key = SedentaryIds.REMINDER_KEY,
                category = SedentaryIds.CATEGORY,
                trigger = Trigger.At(at),
                content = ReminderContent(
                    title = LocalizedText.of("Time to stand up", "Zeit aufzustehen", "该站起来了"),
                    body = LocalizedText.of(
                        "You have been sitting for $sittingMinutes min. Stand up and move for a few minutes.",
                        "Du sitzt seit $sittingMinutes Min. Steh auf und beweg dich ein paar Minuten.",
                        "你已经坐了 $sittingMinutes 分钟。站起来活动几分钟吧。",
                    ),
                    mergeHint = mapOf(
                        HYDRATION_CATEGORY to ReminderContent(
                            LocalizedText.of("Time for a break", "Zeit für eine Pause", "该休息一下了"),
                            LocalizedText.of(
                                "Stand up, take a walk — and grab a glass of water.",
                                "Steh auf, geh ein paar Schritte – und hol dir ein Glas Wasser.",
                                "站起来走一走——顺便喝杯水。",
                            ),
                        ),
                    ),
                ),
                actions = listOf(
                    ReminderAction.Snooze(
                        "snooze",
                        LocalizedText.of("Snooze ${config.snooze.inWholeMinutes} min", "Später (${config.snooze.inWholeMinutes} Min.)", "${config.snooze.inWholeMinutes} 分钟后提醒"),
                        config.snooze,
                    ),
                    ReminderAction.Acknowledge("ok", LocalizedText.of("OK", "OK", "知道了")),
                ),
                context = mapOf("boutMs" to JsonPrimitive(at - start)),
            ),
        )
    }

    private fun insideWorkHours(t: Long): Long? {
        val zone = ctx.clock.zone
        val date = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        for (d in listOf(date.minusDays(1), date)) {
            if (t in config.workHours.occurrence(d, zone)) return t
        }
        val today = config.workHours.occurrence(date, zone)
        return if (t < today.first) today.first else null
    }

    private companion object {
        /** The hydration plugin's category by its contract string; plugins never depend on each other. */
        const val HYDRATION_CATEGORY = "hydration.drink"
    }
}

/** Self-registration: adding this module as a dependency of :app is enough for the host to discover the plugin. */
@Module
@InstallIn(SingletonComponent::class)
object SedentaryPluginModule {
    @Provides
    @IntoSet
    fun provideSedentaryPluginFactory(): PluginFactory = SedentaryPluginFactory
}
