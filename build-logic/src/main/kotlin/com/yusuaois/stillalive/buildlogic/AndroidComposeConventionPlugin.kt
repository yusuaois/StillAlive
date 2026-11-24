package com.yusuaois.stillalive.buildlogic

import com.android.build.api.dsl.CommonExtension
import org.gradle.api.Plugin
import org.gradle.api.Project

/** Enables Jetpack Compose in an Android module. Apply after the application/library convention. */
class AndroidComposeConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("org.jetbrains.kotlin.plugin.compose")

            val android = extensions.getByType(CommonExtension::class.java)
            android.buildFeatures.compose = true

            val bom = dependencies.platform(libs.lib("compose-bom"))
            dependencies.add("implementation", bom)
            dependencies.add("implementation", libs.lib("compose-ui"))
            dependencies.add("implementation", libs.lib("compose-ui-graphics"))
            dependencies.add("implementation", libs.lib("compose-ui-tooling-preview"))
            dependencies.add("implementation", libs.lib("compose-material3"))
            dependencies.add("debugImplementation", libs.lib("compose-ui-tooling"))
            dependencies.add("testImplementation", bom)
            dependencies.add("androidTestImplementation", bom)
        }
    }
}
