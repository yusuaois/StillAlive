package com.yusuaois.stillalive.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project

/** Hilt in an Android module (application or library), annotation processing via KSP. */
class HiltAndroidConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.google.devtools.ksp")
            pluginManager.apply("com.google.dagger.hilt.android")
            dependencies.add("implementation", libs.lib("hilt-android"))
            dependencies.add("ksp", libs.lib("hilt-compiler"))
        }
    }
}

/**
 * Hilt in a pure JVM module: only `hilt-core` (e.g. `@InstallIn(SingletonComponent::class)` modules that contribute
 * multibindings, such as a feature module's `PluginFactory`). The app's Hilt aggregation picks them up.
 */
class HiltJvmConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.google.devtools.ksp")
            dependencies.add("implementation", libs.lib("hilt-core"))
            dependencies.add("ksp", libs.lib("hilt-compiler"))
        }
    }
}

/** kotlinx.serialization compiler plugin plus the JSON runtime. */
class SerializationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("org.jetbrains.kotlin.plugin.serialization")
            dependencies.add("implementation", libs.lib("kotlinx-serialization-json"))
        }
    }
}

/**
 * A StillAlive plugin module (`:feature:*`): pure JVM, sees only `:core:plugin-api` and `:core:model`,
 * contributes its `PluginFactory` through Hilt.
 */
class FeaturePluginConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("stillalive.jvm.library")
            pluginManager.apply("stillalive.hilt.jvm")
            pluginManager.apply("stillalive.serialization")
            dependencies.add("implementation", dependencies.project(mapOf("path" to ":core:plugin-api")))
            dependencies.add("implementation", dependencies.project(mapOf("path" to ":core:model")))
            dependencies.add("testImplementation", dependencies.project(mapOf("path" to ":core:testing")))
        }
    }
}
