package com.yusuaois.stillalive

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.datahub.DataCatalog
import com.yusuaois.stillalive.core.model.widget.WidgetPresets
import com.yusuaois.stillalive.core.model.widget.WidgetValidation
import com.yusuaois.stillalive.core.pluginapi.PluginFactory
import com.yusuaois.stillalive.core.runtime.CoreCatalog
import com.yusuaois.stillalive.core.runtime.DashboardService
import com.yusuaois.stillalive.core.model.data.ExportPeriod
import com.yusuaois.stillalive.feature.activity.ActivityPluginFactory
import com.yusuaois.stillalive.feature.export.ExportPluginFactory
import com.yusuaois.stillalive.feature.safety.SafetyManifest
import com.yusuaois.stillalive.feature.safety.SafetyPluginFactory
import com.yusuaois.stillalive.feature.hydration.HydrationPluginFactory
import com.yusuaois.stillalive.feature.sedentary.SedentaryPluginFactory
import org.junit.Test
import java.io.File

/** Every ID a built-in plugin publishes has a row in the data contract, and the manifests register cleanly. */
class DataContractTest {

    private val contract = File(requireNotNull(System.getProperty("stillalive.dataContract"))).readText()
    private val plugins: List<PluginFactory> = listOf(SedentaryPluginFactory, HydrationPluginFactory, ActivityPluginFactory, ExportPluginFactory(), SafetyPluginFactory)

    @Test
    fun `every plugin ID is documented`() {
        val missing = plugins.flatMap { f ->
            val m = f.manifest
            m.metrics.map { it.id.value } + m.states.map { it.id.value } + m.events.map { it.type.value } + m.reminderCategories.map { it.id }
        }.filterNot { "`$it`" in contract }
        assertThat(missing).isEmpty()
    }

    @Test
    fun `core and plugin catalogs register together without conflicts`() {
        val catalog = DataCatalog()
        CoreCatalog.registerInto(catalog)
        plugins.forEach { f -> catalog.register(f.manifest.id, f.manifest.metrics, f.manifest.states, f.manifest.events, f.manifest.streams) }
        assertThat(catalog.metrics.map { it.id.value }).containsAtLeast("sedentary.sitting_time", "hydration.intake", "core.activity.steps", "activity.recent_steps")
    }

    @Test
    fun `every default widget validates against the full catalog`() {
        val catalog = DataCatalog()
        CoreCatalog.registerInto(catalog)
        plugins.forEach { f -> catalog.register(f.manifest.id, f.manifest.metrics, f.manifest.states, f.manifest.events, f.manifest.streams) }
        val specs = DashboardService.CORE_WIDGETS + plugins.flatMap { it.manifest.defaultWidgets }
        val dynamic = listOf(SafetyManifest.statusWidget, SafetyManifest.pauseWidget)
        assertThat(dynamic.associate { it.id to WidgetPresets.validate(it, catalog) }.filterValues { it is WidgetValidation.Invalid }).isEmpty()
        val invalid = specs.associate { it.id to WidgetPresets.validate(it, catalog) }.filterValues { it is WidgetValidation.Invalid }
        assertThat(invalid).isEmpty()
        assertThat(specs.map { it.id }).containsAtLeast(
            "current-posture", "today-timeline", "sedentary-bout", "sitting-today", "active-today", "hydration-progress", "hydration-next",
        )
        assertThat(specs.filter { it.page == "home" }.map { it.id }).containsAtLeast(
            "activity-steps-today", "activity-motion", "activity-intensity", "hydration-progress", "hydration-quick-add",
        )
        assertThat(specs.map { it.page }.toSet()).containsExactly("home", "activity", "hydration", "statistics")
    }

    @Test
    fun `exactly the agreed aggregates are exportable`() {
        val catalog = DataCatalog()
        CoreCatalog.registerInto(catalog)
        plugins.forEach { f -> catalog.register(f.manifest.id, f.manifest.metrics, f.manifest.states, f.manifest.events, f.manifest.streams) }
        val exported = catalog.metrics.filter { it.export.allowed }.associate { it.export.key to (it.id.value to it.export.period) }
        assertThat(exported).containsExactly(
            "steps", "core.activity.steps" to ExportPeriod.BUCKET,
            "walkingMin", "activity.walking_time" to ExportPeriod.BUCKET,
            "sedentaryMin", "sedentary.sitting_time" to ExportPeriod.BUCKET,
            "intakeMl", "hydration.intake" to ExportPeriod.BUCKET,
            "rounds", "hydration.rounds" to ExportPeriod.BUCKET,
            "roundsResponded", "hydration.rounds_responded" to ExportPeriod.BUCKET,
            "goalCompletion", "hydration.progress" to ExportPeriod.DAY,
            "safetyAlertSince", "safety.alert_since" to ExportPeriod.CHANGE,
        )
        exported.keys.forEach { assertThat(contract).contains("`$it`") }
    }

    @Test
    fun `every health-related setting is marked`() {
        val health = plugins.flatMap { f -> f.manifest.settings.fields.filter { it.healthRelated }.map { "${f.manifest.id.value}.${it.key}" } }
        assertThat(health).containsExactly(
            "sedentary.threshold", "sedentary.repeat_after", "sedentary.min_bout_start", "sedentary.min_break",
            "hydration.daily_goal", "hydration.step_bonus", "activity.intensity_medium", "activity.intensity_high",
        )
    }
}
