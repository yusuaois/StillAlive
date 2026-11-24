package com.yusuaois.stillalive.core.model.widget

import com.yusuaois.stillalive.core.model.text.LocalizedText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Dashboard widget specification: one JSON schema for built-in plugins, scripts and user-created widgets, shown on
 * [page]. Bindings are metric, state or event bindings; per-preset schemas and validation are in [WidgetPresets].
 */
@Serializable
data class WidgetSpec(
    val id: String,
    val preset: String,
    val title: LocalizedText,
    val bindings: JsonObject = JsonObject(emptyMap()),
    val options: JsonObject = JsonObject(emptyMap()),
    /** 1 = half width, 2 = full width. */
    val span: Int = 1,
    val page: String = HOME,
) {
    init {
        require(id.matches(Regex("^[a-z0-9][a-z0-9_-]{0,47}$"))) { "Invalid widget id '$id'" }
        require(span in 1..2) { "span must be 1 or 2" }
        require(page in PAGES) { "page must be one of $PAGES" }
    }

    companion object {
        const val HOME = "home"
        const val ACTIVITY = "activity"
        const val HYDRATION = "hydration"
        const val STATISTICS = "statistics"
        val PAGES = listOf(HOME, ACTIVITY, HYDRATION, STATISTICS)

        val PRESETS = setOf("status", "kpi", "progress", "line", "bar", "timeline", "countdown", "list", "actions", "day_summary", "table", "pivot")
    }
}
