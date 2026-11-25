package com.yusuaois.stillalive.core.runtime.timeline

import com.yusuaois.stillalive.core.ml.smoothing.PostureMapper
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture
import kotlin.time.Duration

/** One span of a scripted timeline: [start, end) in [activity]. */
data class TimelineSpan(val start: Long, val end: Long, val activity: ActivityClass, val confidence: Float = DEFAULT_CONFIDENCE) {
    init {
        require(end > start) { "Empty span at $start" }
    }

    val posture: Posture get() = PostureMapper.map(activity)
    val durationMs: Long get() = end - start

    companion object {
        const val DEFAULT_CONFIDENCE = 0.95f
    }
}

/**
 * A scripted, contiguous sequence of activities (the posture-timeline DSL). The history pre-roll builds its days with
 * it; scenario tests use the same DSL through `:core:testing`.
 */
class PostureTimeline(val spans: List<TimelineSpan>) {
    init {
        require(spans.isNotEmpty()) { "A timeline needs at least one span" }
        spans.zipWithNext().forEach { (a, b) -> require(a.end == b.start) { "Spans must be contiguous: ${a.end} != ${b.start}" } }
    }

    val start: Long get() = spans.first().start
    val end: Long get() = spans.last().end

    fun spanAt(t: Long): TimelineSpan? = spans.firstOrNull { t >= it.start && t < it.end }

    /** Time in [posture] within [from, to). */
    fun timeIn(posture: Posture, from: Long = start, to: Long = end): Long =
        spans.filter { it.posture == posture }.sumOf { maxOf(0L, minOf(it.end, to) - maxOf(it.start, from)) }

    fun shiftedBy(ms: Long) = PostureTimeline(spans.map { it.copy(start = it.start + ms, end = it.end + ms) })

    /** Consecutive spans of the same activity merged (what the recorder will write). */
    fun merged(): PostureTimeline = PostureTimeline(
        spans.fold(mutableListOf()) { acc, s ->
            val last = acc.lastOrNull()
            if (last != null && last.activity == s.activity) acc[acc.lastIndex] = last.copy(end = s.end) else acc += s
            acc
        },
    )
}

@DslMarker
annotation class TimelineDsl

@TimelineDsl
class PostureTimelineBuilder internal constructor(start: Long) {
    private val spans = mutableListOf<TimelineSpan>()

    /** Epoch ms where the next span begins. */
    var cursor: Long = start
        private set

    fun activity(activity: ActivityClass, duration: Duration, confidence: Float = TimelineSpan.DEFAULT_CONFIDENCE) {
        val ms = duration.inWholeMilliseconds
        require(ms > 0) { "Duration must be positive" }
        spans += TimelineSpan(cursor, cursor + ms, activity, confidence)
        cursor += ms
    }

    fun sit(duration: Duration) = activity(ActivityClass.SITTING, duration)
    fun stand(duration: Duration) = activity(ActivityClass.STANDING, duration)
    fun walk(duration: Duration) = activity(ActivityClass.WALKING, duration)
    fun upstairs(duration: Duration) = activity(ActivityClass.WALKING_UPSTAIRS, duration)
    fun downstairs(duration: Duration) = activity(ActivityClass.WALKING_DOWNSTAIRS, duration)
    fun lie(duration: Duration) = activity(ActivityClass.LYING, duration)
    fun unknown(duration: Duration) = activity(ActivityClass.UNKNOWN, duration)

    fun repeat(times: Int, block: PostureTimelineBuilder.() -> Unit) {
        kotlin.repeat(times) { block() }
    }

    internal fun build() = PostureTimeline(spans.toList())
}

/** `postureTimeline(t("09:00")) { walk(5.minutes); sit(50.minutes); stand(30.seconds); sit(20.minutes) }` */
fun postureTimeline(start: Long, block: PostureTimelineBuilder.() -> Unit): PostureTimeline =
    PostureTimelineBuilder(start).apply(block).build()
