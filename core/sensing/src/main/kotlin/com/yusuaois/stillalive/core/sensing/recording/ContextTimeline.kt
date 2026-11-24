package com.yusuaois.stillalive.core.sensing.recording

/**
 * Context signals of a recording that the motion sensors cannot see: screen, continuous screen-on time in ms (0 while
 * off), charging, media, proximity, light, and vendor/hardware detectors as reference columns. `null` = unknown.
 */
data class ContextValues(
    val screenUnlocked: Boolean? = null,
    val screenOnMs: Long? = null,
    val charging: Boolean? = null,
    val mediaActive: Boolean? = null,
    val proximityCm: Float? = null,
    val lightLux: Float? = null,
    val vendorPocket: Float? = null,
    val hwStationary: Boolean? = null,
) {
    companion object {
        val UNKNOWN = ContextValues()
    }
}

enum class ContextSignal { SCREEN, CHARGING, MEDIA, PROXIMITY, LIGHT, VENDOR_POCKET, HW_STATIONARY }

/** Screen states as in `core.device.screen`. */
enum class ScreenState { OFF, ON, UNLOCKED }

/**
 * Changes of the context signals over time; a value applies from its timestamp on, like [LabelTimeline]. Thread-safe:
 * sensor callbacks and state collectors write, the recording writer reads (frames arrive in time order, so old
 * entries can be [pruned][prune]).
 */
class ContextTimeline {
    private class Entry(val at: Long, val value: Any?)

    private val entries = HashMap<ContextSignal, ArrayList<Entry>>()
    private val screenOnSince = ArrayList<Entry>()

    @Synchronized
    fun setScreen(at: Long, state: ScreenState?) {
        val previous = last(ContextSignal.SCREEN) as ScreenState?
        add(ContextSignal.SCREEN, at, state)
        val on = state == ScreenState.ON || state == ScreenState.UNLOCKED
        val wasOn = previous == ScreenState.ON || previous == ScreenState.UNLOCKED
        if (on && !wasOn) screenOnSince += Entry(at, at)
        if (!on && wasOn) screenOnSince += Entry(at, null)
    }

    @Synchronized
    fun set(signal: ContextSignal, at: Long, value: Any?) {
        require(signal != ContextSignal.SCREEN) { "use setScreen" }
        if (last(signal) != value || entries[signal].isNullOrEmpty()) add(signal, at, value)
    }

    @Synchronized
    fun valuesAt(t: Long): ContextValues {
        val screen = valueAt(ContextSignal.SCREEN, t) as ScreenState?
        val onSince = screenOnSince.lastOrNull { it.at <= t }?.value as Long?
        return ContextValues(
            screenUnlocked = screen?.let { it == ScreenState.UNLOCKED },
            screenOnMs = when {
                screen == null -> null
                screen == ScreenState.OFF -> 0
                else -> onSince?.let { (t - it).coerceAtLeast(0) }
            },
            charging = valueAt(ContextSignal.CHARGING, t) as Boolean?,
            mediaActive = valueAt(ContextSignal.MEDIA, t) as Boolean?,
            proximityCm = valueAt(ContextSignal.PROXIMITY, t) as Float?,
            lightLux = valueAt(ContextSignal.LIGHT, t) as Float?,
            vendorPocket = valueAt(ContextSignal.VENDOR_POCKET, t) as Float?,
            hwStationary = valueAt(ContextSignal.HW_STATIONARY, t) as Boolean?,
        )
    }

    /** Drops entries that frames at or after [before] can no longer need (the last one before stays). */
    @Synchronized
    fun prune(before: Long) {
        (entries.values + listOf(screenOnSince)).forEach { list ->
            val keepFrom = list.indexOfLast { it.at <= before }
            if (keepFrom > 0) list.subList(0, keepFrom).clear()
        }
    }

    private fun add(signal: ContextSignal, at: Long, value: Any?) {
        val list = entries.getOrPut(signal) { ArrayList() }
        list.removeAll { it.at > at }
        list += Entry(at, value)
    }

    private fun last(signal: ContextSignal): Any? = entries[signal]?.lastOrNull()?.value

    private fun valueAt(signal: ContextSignal, t: Long): Any? {
        val list = entries[signal] ?: return null
        var lo = 0
        var hi = list.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (list[mid].at <= t) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return if (found >= 0) list[found].value else null
    }
}
