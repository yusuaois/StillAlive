package com.yusuaois.stillalive.buildlogic

import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/**
 * Android library module. Kotlin support is built into AGP 9 — `org.jetbrains.kotlin.android` must not be applied;
 * Kotlin's jvmTarget follows `compileOptions.targetCompatibility`.
 */
class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.library")

            extensions.configure<LibraryExtension> {
                compileSdk = libs.versionOf("compileSdk").toInt()
                compileSdkMinor = libs.versionOf("compileSdkMinor").toInt()
                defaultConfig {
                    minSdk = libs.versionOf("minSdk").toInt()
                    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                }
                compileOptions {
                    sourceCompatibility = BuildConfigValues.JAVA_VERSION
                    targetCompatibility = BuildConfigValues.JAVA_VERSION
                }
                testOptions {
                    unitTests.isIncludeAndroidResources = true
                }
                lint {
                    abortOnError = true
                    warningsAsErrors = false
                }
            }

            dependencies.add("implementation", libs.lib("kotlinx-coroutines-core"))
            dependencies.add("implementation", libs.lib("kotlinx-coroutines-android"))
            addCommonTestDependencies()
            registerForbiddenApiCheck()
        }
    }
}
