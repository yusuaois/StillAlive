package com.yusuaois.stillalive.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/** Configures the Android application module: SDK levels from the version catalog, Java 17, lint, forbidden-API scan. */
class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.application")

            extensions.configure<ApplicationExtension> {
                compileSdk = libs.versionOf("compileSdk").toInt()
                compileSdkMinor = libs.versionOf("compileSdkMinor").toInt()
                defaultConfig {
                    minSdk = libs.versionOf("minSdk").toInt()
                    targetSdk = libs.versionOf("targetSdk").toInt()
                    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                }
                compileOptions {
                    sourceCompatibility = BuildConfigValues.JAVA_VERSION
                    targetCompatibility = BuildConfigValues.JAVA_VERSION
                }
                buildTypes {
                    getByName("release") {
                        isMinifyEnabled = false
                        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
                    }
                }
                packaging {
                    resources {
                        excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/LICENSE*", "/META-INF/NOTICE*")
                    }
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
