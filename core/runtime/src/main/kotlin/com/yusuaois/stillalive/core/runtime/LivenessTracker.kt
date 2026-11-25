package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.datahub.DataHub
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.query.EventFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Signs of life for the safety check: getting up or moving, steps, screen unlocked, power source changed, app used, and
 * changes caused on the phone (call begun or ended, media started or stopped, headset (dis)connected). Publishes
 * `core.liveness.last_signal_at` (at most one point per minute) and `core.liveness.signal` (at most one per 5 min).
 */
class LivenessTracker(private val hub: DataHub) {
    private val mutex = Mutex()
    private var lastPoint = Long.MIN_VALUE
    private var lastEvent = Long.MIN_VALUE
    @Volatile private var alertShownAt: Long? = null

    fun start(scope: CoroutineScope) {
        scope.launch {
            hub.eventFlow(EventFilter(CoreIds.POSTURE_CHANGED.value)).collect { e ->
                val to = e.payload["to"]?.jsonPrimitive?.content
                if (to == "ACTIVE" || to == "STANDING") signal(e.at, SOURCE_MOTION)
            }
        }
        scope.launch { hub.pointFlow(CoreIds.STEPS).collect { if (it.value > 0) signal(it.at, SOURCE_STEPS) } }
        scope.launch {
            hub.eventFlow(EventFilter(REMINDER_ESCALATED)).collect { e ->
                if (e.payload["reason"]?.jsonPrimitive?.content == FULL_SCREEN) alertShownAt = e.at
            }
        }
        scope.launch {
            hub.state(CoreIds.SCREEN).collect { s ->
                val since = s.since ?: return@collect
                if (s.value == "UNLOCKED" && !wokenByAlert(since)) signal(since, SOURCE_SCREEN)
            }
        }
        scope.launch { hub.state(CoreIds.CHARGING).drop(1).collect { s -> s.since?.let { signal(it, SOURCE_CHARGING) } } }
        scope.launch { hub.eventFlow(EventFilter(CoreIds.APP_INTERACTION.value)).collect { signal(it.at, SOURCE_APP) } }
        changes(scope, CoreIds.CALL, SOURCE_CALL) { from, to -> to == CALL_ACTIVE || from == CALL_ACTIVE }
        changes(scope, CoreIds.MEDIA, SOURCE_MEDIA) { _, _ -> true }
        changes(scope, CoreIds.HEADSET, SOURCE_HEADSET) { _, _ -> true }
    }

    /**
     * A sign of life when [state] changes from one known value to another and [counts] agrees. The first value a
     * source reports (sensing started) and repeats of the same value are no change.
     */
    private fun changes(scope: CoroutineScope, state: StateId, source: String, counts: (from: String, to: String) -> Boolean) {
        scope.launch {
            var previous: String? = null
            hub.state(state).collect { s ->
                val value = s.value ?: return@collect
                val from = previous
                previous = value
                if (from != null && from != value && counts(from, value)) signal(s.since ?: return@collect, source)
            }
        }
    }

    /** True if the screen came on at [at] within [ALERT_WAKE_MS] after the app's own full-screen alarm, which wakes it. */
    private fun wokenByAlert(at: Long): Boolean = alertShownAt?.let { at >= it && at - it <= ALERT_WAKE_MS } ?: false

    suspend fun signal(at: Long, source: String) = mutex.withLock {
        if (at >= lastPoint + MINUTE) {
            hub.pushPoint(MetricPoint(CoreIds.LAST_SIGNAL_AT, at, at.toDouble()))
            lastPoint = at
        }
        if (at >= lastEvent + EVENT_GAP) {
            hub.appendEvent(Event(type = CoreIds.LIVENESS_SIGNAL, at = at, source = PluginId.CORE, payload = buildJsonObject { put("source", source) }))
            lastEvent = at
        }
    }

    companion object {
        const val SOURCE_MOTION = "MOTION"
        const val SOURCE_STEPS = "STEPS"
        const val SOURCE_SCREEN = "SCREEN"
        const val SOURCE_CHARGING = "CHARGING"
        const val SOURCE_APP = "APP"
        const val SOURCE_CALL = "CALL"
        const val SOURCE_MEDIA = "MEDIA"
        const val SOURCE_HEADSET = "HEADSET"
        val SOURCES = listOf(SOURCE_MOTION, SOURCE_STEPS, SOURCE_SCREEN, SOURCE_CHARGING, SOURCE_APP, SOURCE_CALL, SOURCE_MEDIA, SOURCE_HEADSET)
        private const val CALL_ACTIVE = "IN_CALL"
        private const val MINUTE = 60_000L
        private const val EVENT_GAP = 5 * 60_000L
        const val ALERT_WAKE_MS = 10_000L
        private const val REMINDER_ESCALATED = "core.reminder.escalated"
        private const val FULL_SCREEN = "FULL_SCREEN"
    }
}
