package com.yusuaois.stillalive.feature.activity

import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.SettingField
import com.yusuaois.stillalive.core.pluginapi.SettingsSchema
import com.yusuaois.stillalive.core.pluginapi.SettingsValues
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** IDs of the activity namespace; core IDs are referenced by their contract strings. */
object ActivityIds {
    val STEPS = MetricId("core.activity.steps")
    val SENSING = StateId("core.sensing.status")

    val MOTION = StateId("activity.motion")
    val INTENSITY = StateId("activity.intensity")
    val RECENT_STEPS = MetricId("activity.recent_steps")
    val WALKING_TIME = MetricId("activity.walking_time")
}

/** Walking or still, from the steps of the recent walking window. */
enum class Motion { WALKING, STILL }

/** Activity intensity index from the steps of the intensity window (default 30 min). */
enum class Intensity { LOW, MEDIUM, HIGH }

/** Default values of the activity plugin, defined in one place. */
object ActivityDefaults {
    val WALKING_WINDOW = 60.seconds
    const val WALKING_MIN_STEPS = 20
    val INTENSITY_WINDOW = 30.minutes
    const val INTENSITY_MEDIUM_STEPS = 500
    const val INTENSITY_HIGH_STEPS = 1_500

    val INTENSITY_REFRESH = 1.minutes
}

data class ActivityConfig(
    val walkingWindow: Duration = ActivityDefaults.WALKING_WINDOW,
    val walkingMinSteps: Int = ActivityDefaults.WALKING_MIN_STEPS,
    val intensityWindow: Duration = ActivityDefaults.INTENSITY_WINDOW,
    val mediumSteps: Int = ActivityDefaults.INTENSITY_MEDIUM_STEPS,
    val highSteps: Int = ActivityDefaults.INTENSITY_HIGH_STEPS,
) {
    val effectiveHighSteps: Int get() = maxOf(highSteps, mediumSteps + 1)
}

/** The motion and intensity rules as pure functions. */
object ActivityRules {
    fun motion(stepsInWindow: Double, c: ActivityConfig): Motion = if (stepsInWindow >= c.walkingMinSteps) Motion.WALKING else Motion.STILL

    /** < medium → LOW, medium until below high → MEDIUM, ≥ high → HIGH (defaults: < 500, 500–1 499, ≥ 1 500). */
    fun intensity(stepsInWindow: Double, c: ActivityConfig): Intensity = when {
        stepsInWindow >= c.effectiveHighSteps -> Intensity.HIGH
        stepsInWindow >= c.mediumSteps -> Intensity.MEDIUM
        else -> Intensity.LOW
    }
}

object ActivitySettings {
    const val WALKING_WINDOW = "walking_window"
    const val WALKING_MIN_STEPS = "walking_min_steps"
    const val INTENSITY_WINDOW = "intensity_window"
    const val MEDIUM_STEPS = "intensity_medium"
    const val HIGH_STEPS = "intensity_high"

    private const val SECOND = 1_000L
    private const val MINUTE = 60_000L

    val schema = SettingsSchema(
        listOf(
            SettingField.DurationField(
                WALKING_WINDOW, LocalizedText.of("Walking: steps counted over", "Gehen: Schritte gezählt über", "行走：统计步数的时间窗口"),
                defaultMs = ActivityDefaults.WALKING_WINDOW.inWholeMilliseconds, minMs = 30 * SECOND, maxMs = 300 * SECOND, displayUnit = "s",
            ),
            SettingField.IntField(
                WALKING_MIN_STEPS, LocalizedText.of("Walking from (steps in that time)", "Gehen ab (Schritte in dieser Zeit)", "判定为行走的步数（该时间内）"),
                default = ActivityDefaults.WALKING_MIN_STEPS, min = 5, max = 200, step = 5, unit = "steps",
            ),
            SettingField.DurationField(
                INTENSITY_WINDOW, LocalizedText.of("Activity index: steps of the last", "Aktivitätsindex: Schritte der letzten", "活动指数：统计最近多长时间的步数"),
                defaultMs = ActivityDefaults.INTENSITY_WINDOW.inWholeMilliseconds, minMs = 10 * MINUTE, maxMs = 120 * MINUTE,
            ),
            SettingField.IntField(
                MEDIUM_STEPS, LocalizedText.of("Activity index medium from", "Aktivitätsindex mittel ab", "活动指数“中”的起点"),
                default = ActivityDefaults.INTENSITY_MEDIUM_STEPS, min = 100, max = 5_000, step = 50, unit = "steps", healthRelated = true,
            ),
            SettingField.IntField(
                HIGH_STEPS, LocalizedText.of("Activity index high from", "Aktivitätsindex hoch ab", "活动指数“高”的起点"),
                default = ActivityDefaults.INTENSITY_HIGH_STEPS, min = 200, max = 10_000, step = 100, unit = "steps", healthRelated = true,
            ),
        ),
    )

    fun config(v: SettingsValues) = ActivityConfig(
        walkingWindow = v.long(WALKING_WINDOW).milliseconds,
        walkingMinSteps = v.int(WALKING_MIN_STEPS),
        intensityWindow = v.long(INTENSITY_WINDOW).milliseconds,
        mediumSteps = v.int(MEDIUM_STEPS),
        highSteps = v.int(HIGH_STEPS),
    )
}
