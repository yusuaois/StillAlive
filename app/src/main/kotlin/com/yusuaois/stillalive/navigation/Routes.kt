package com.yusuaois.stillalive.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.ui.graphics.vector.ImageVector
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import kotlinx.serialization.Serializable

@Serializable data object HomeRoute
@Serializable data object ActivityRoute
@Serializable data object HydrationRoute
@Serializable data object StatisticsRoute
@Serializable data object MoreRoute
@Serializable data object PluginsRoute
@Serializable data object ScriptsRoute
@Serializable data object DataRoute
@Serializable data object SettingsRoute
@Serializable data object DebugRoute
@Serializable data object ExportRoute
@Serializable data object SafetyRoute
@Serializable data object CalibrationRoute
@Serializable data object RecordingRoute
@Serializable data object OnboardingRoute

/** The add-widget wizard; [page] is the dashboard page it was opened from. */
@Serializable data class AddWidgetRoute(val page: String = WidgetSpec.HOME)

/** The script editor: an existing script, a new one from an example ([template]) or an imported file ([draft]). */
@Serializable data class ScriptEditorRoute(val scriptId: String? = null, val template: String? = null, val draft: Boolean = false)

/**
 * Destinations in the bottom bar: four dashboard pages built from widget specs ([page]) and More
 * (Plugins, Scripts, Data, Debug). Settings live in the top bar.
 */
enum class TopLevelDestination(val route: Any, val icon: ImageVector, @param:StringRes val label: Int, val page: String?) {
    HOME(HomeRoute, Icons.Filled.Home, R.string.nav_home, WidgetSpec.HOME),
    ACTIVITY(ActivityRoute, AppIcons.Walk, R.string.nav_activity, WidgetSpec.ACTIVITY),
    HYDRATION(HydrationRoute, AppIcons.WaterDrop, R.string.nav_hydration, WidgetSpec.HYDRATION),
    STATISTICS(StatisticsRoute, AppIcons.BarChart, R.string.nav_statistics, WidgetSpec.STATISTICS),
    MORE(MoreRoute, AppIcons.MoreHoriz, R.string.nav_more, null),
}
