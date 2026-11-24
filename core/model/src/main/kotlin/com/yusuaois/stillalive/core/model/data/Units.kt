package com.yusuaois.stillalive.core.model.data

/** Canonical unit IDs. The UI converts to display units (min, h, %, l). */
object Units {
    const val METRE_PER_SECOND_SQUARED = "m/s2"
    const val METRE_PER_SECOND_CUBED = "m/s3"
    const val RADIAN_PER_SECOND = "rad/s"
    const val RADIAN = "rad"
    const val HERTZ = "hz"
    const val MILLISECOND = "ms"
    const val SECOND = "s"
    const val EPOCH_MILLISECOND = "epoch_ms"
    const val MILLILITRE = "ml"
    const val STEPS = "steps"
    const val COUNT = "count"
    const val RATIO = "ratio"
    const val DIMENSIONLESS = "1"

    val ALL: Set<String> = setOf(
        METRE_PER_SECOND_SQUARED, METRE_PER_SECOND_CUBED, RADIAN_PER_SECOND, RADIAN, HERTZ, MILLISECOND, SECOND,
        EPOCH_MILLISECOND, MILLILITRE, STEPS, COUNT, RATIO, DIMENSIONLESS,
    )
}
