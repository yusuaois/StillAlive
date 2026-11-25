package com.yusuaois.stillalive.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.yusuaois.stillalive.R
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.ui.more.MoreEntry
import com.yusuaois.stillalive.ui.more.MoreScreen
import com.yusuaois.stillalive.ui.data.DataScreen
import com.yusuaois.stillalive.ui.debug.DebugScreen
import com.yusuaois.stillalive.ui.export.ExportScreen
import com.yusuaois.stillalive.ui.safety.SafetyScreen
import com.yusuaois.stillalive.ui.debug.RecordingScreen
import com.yusuaois.stillalive.ui.home.AddWidgetScreen
import com.yusuaois.stillalive.ui.home.HomeScreen
import com.yusuaois.stillalive.ui.onboarding.OnboardingScreen
import com.yusuaois.stillalive.ui.plugins.PluginsScreen
import com.yusuaois.stillalive.ui.scripts.ScriptEditorScreen
import com.yusuaois.stillalive.ui.scripts.ScriptsScreen
import com.yusuaois.stillalive.ui.settings.CalibrationScreen
import com.yusuaois.stillalive.ui.settings.SettingsScreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StillAliveRoot(startWithOnboarding: Boolean = false) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val destination = backStackEntry?.destination
    val topLevel = TopLevelDestination.entries.firstOrNull { destination.isOn(it.route) }
    val tab = topLevel ?: TopLevelDestination.MORE.takeIf { MORE_PAGES.any { destination.isOn(it) } }
    val onboarding = destination.isOn(OnboardingRoute)

    Scaffold(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        topBar = {
            if (!onboarding) TopAppBar(
                title = { Text(stringResource(titleOf(destination, topLevel))) },
                navigationIcon = {
                    if (topLevel == null && navController.previousBackStackEntry != null) {
                        IconButton(onClick = { navController.navigateUp() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { navController.navigateSingleTop(SettingsRoute) }, modifier = Modifier.testTag("nav_settings")) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.nav_settings))
                    }
                },
            )
        },
        bottomBar = {
            if (!onboarding) NavigationBar {
                TopLevelDestination.entries.forEach { item ->
                    NavigationBarItem(
                        selected = item == tab,
                        modifier = Modifier.testTag("tab_${item.name.lowercase()}"),
                        onClick = {
                            // detail page: back to the tab's root, else saveState keeps the detail page as the tab
                            val backToRoot = topLevel == null && navController.popBackStack(item.route, inclusive = false)
                            if (!backToRoot) {
                                navController.navigate(item.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        },
                        icon = { Icon(item.icon, contentDescription = null) },
                        label = { Text(stringResource(item.label), maxLines = 1, softWrap = false) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = if (startWithOnboarding) OnboardingRoute else HomeRoute,
            modifier = Modifier.padding(padding),
        ) {
            composable<HomeRoute> { HomeScreen(WidgetSpec.HOME, onAddWidget = { navController.navigateSingleTop(AddWidgetRoute(it)) }) }
            composable<ActivityRoute> { HomeScreen(WidgetSpec.ACTIVITY, onAddWidget = { navController.navigateSingleTop(AddWidgetRoute(it)) }) }
            composable<HydrationRoute> { HomeScreen(WidgetSpec.HYDRATION, onAddWidget = { navController.navigateSingleTop(AddWidgetRoute(it)) }) }
            composable<StatisticsRoute> { HomeScreen(WidgetSpec.STATISTICS, onAddWidget = { navController.navigateSingleTop(AddWidgetRoute(it)) }) }
            composable<MoreRoute> {
                MoreScreen(onOpen = { entry ->
                    navController.navigateSingleTop(
                        when (entry) {
                            MoreEntry.PLUGINS -> PluginsRoute
                            MoreEntry.SCRIPTS -> ScriptsRoute
                            MoreEntry.DATA -> DataRoute
                            MoreEntry.DEBUG -> DebugRoute
                            MoreEntry.EXPORT -> ExportRoute
                            MoreEntry.SAFETY -> SafetyRoute
                        },
                    )
                })
            }
            composable<AddWidgetRoute> { AddWidgetScreen(onDone = { navController.popBackStack() }) }
            composable<PluginsRoute> { PluginsScreen() }
            composable<ScriptsRoute> { ScriptsScreen(onOpen = { navController.navigateSingleTop(it) }) }
            composable<ScriptEditorRoute> { ScriptEditorScreen(onDone = { navController.popBackStack() }) }
            composable<DataRoute> { DataScreen() }
            composable<SettingsRoute> {
                SettingsScreen(
                    onShowOnboarding = { navController.navigateSingleTop(OnboardingRoute) },
                    onOpenExport = { navController.navigateSingleTop(ExportRoute) },
                    onOpenSafety = { navController.navigateSingleTop(SafetyRoute) },
                    onOpenCalibration = { navController.navigateSingleTop(CalibrationRoute) },
                )
            }
            composable<CalibrationRoute> { CalibrationScreen(onDone = { navController.popBackStack() }) }
            composable<ExportRoute> { ExportScreen() }
            composable<SafetyRoute> { SafetyScreen() }
            composable<DebugRoute> { DebugScreen(onOpenRecording = { navController.navigateSingleTop(RecordingRoute) }) }
            composable<RecordingRoute> { RecordingScreen() }
            composable<OnboardingRoute> {
                OnboardingScreen(onFinished = { openDemo ->
                    if (navController.previousBackStackEntry != null) {
                        navController.popBackStack()
                    } else {
                        navController.graph.setStartDestination(HomeRoute)
                        navController.navigate(HomeRoute) { popUpTo(OnboardingRoute) { inclusive = true } }
                    }
                    if (openDemo) navController.navigate(DebugRoute) { launchSingleTop = true }
                })
            }
        }
    }
}

private fun NavDestination?.isOn(route: Any): Boolean = this?.hierarchy?.any { it.hasRoute(route::class) } == true

private val MORE_PAGES: List<Any> = listOf(PluginsRoute, ScriptsRoute, ScriptEditorRoute(), DataRoute, DebugRoute, RecordingRoute, ExportRoute, SafetyRoute)

private fun titleOf(destination: NavDestination?, topLevel: TopLevelDestination?): Int = when {
    topLevel == TopLevelDestination.HOME -> R.string.home_title
    topLevel != null -> topLevel.label
    destination.isOn(PluginsRoute) -> R.string.nav_plugins
    destination.isOn(ScriptsRoute) -> R.string.nav_scripts
    destination.isOn(DataRoute) -> R.string.nav_data
    destination.isOn(SettingsRoute) -> R.string.nav_settings
    destination.isOn(CalibrationRoute) -> R.string.calibration_title
    destination.isOn(DebugRoute) -> R.string.nav_debug
    destination.isOn(ExportRoute) -> R.string.nav_export
    destination.isOn(SafetyRoute) -> R.string.nav_safety
    destination.isOn(RecordingRoute) -> R.string.recording_title
    destination.isOn(OnboardingRoute) -> R.string.onboarding_title
    destination.isOn(AddWidgetRoute()) -> R.string.wizard_title
    destination.isOn(ScriptEditorRoute()) -> R.string.script_editor_title
    else -> R.string.app_name
}

private fun NavHostController.navigateSingleTop(route: Any) = navigate(route) { launchSingleTop = true }
