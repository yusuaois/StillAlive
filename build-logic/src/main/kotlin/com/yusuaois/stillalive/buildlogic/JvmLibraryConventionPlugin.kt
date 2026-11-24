package com.yusuaois.stillalive.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

/** Pure Kotlin/JVM module: no Android APIs, fast JVM tests. */
class JvmLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("org.jetbrains.kotlin.jvm")
            pluginManager.apply("java-library")

            extensions.configure<JavaPluginExtension> {
                sourceCompatibility = BuildConfigValues.JAVA_VERSION
                targetCompatibility = BuildConfigValues.JAVA_VERSION
            }
            tasks.withType<JavaCompile>().configureEach {
                options.release.set(BuildConfigValues.JAVA_RELEASE)
            }
            extensions.configure<KotlinJvmProjectExtension> {
                compilerOptions {
                    jvmTarget.set(JvmTarget.JVM_17)
                    freeCompilerArgs.add("-Xjdk-release=17")
                }
            }

            dependencies.add("implementation", libs.lib("kotlinx-coroutines-core"))
            addCommonTestDependencies()
            registerForbiddenApiCheck()
        }
    }
}
