package com.yusuaois.stillalive.buildlogic

import com.yusuaois.stillalive.buildlogic.guards.ModuleGraphRules
import com.yusuaois.stillalive.buildlogic.guards.VerifyModuleGraphTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.kotlin.dsl.register

/**
 * Applied to the root project only: registers `verifyModuleGraph` and makes the root `check`
 * also run it and the unit tests of build-logic (the guard rules themselves are tested there).
 */
class RootConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            require(this == rootProject) { "stillalive.root must only be applied to the root project" }
            pluginManager.apply("base")

            val root = this
            val verifyModuleGraph = tasks.register<VerifyModuleGraphTask>("verifyModuleGraph") {
                group = "verification"
                description = "Checks project dependencies against the module rules in docs/architecture.md."
                edges.set(
                    providers.provider {
                        root.subprojects.flatMap { project ->
                            project.configurations.flatMap { configuration ->
                                val scope = ModuleGraphRules.scopeOf(configuration.name) ?: return@flatMap emptyList<String>()
                                configuration.dependencies.withType(ProjectDependency::class.java).map { dependency ->
                                    ModuleGraphRules.Edge(project.path, scope, dependency.path).encode()
                                }
                            }
                        }.distinct().sorted()
                    },
                )
                androidModules.set(
                    providers.provider {
                        root.subprojects.filter { project ->
                            project.pluginManager.hasPlugin("com.android.application") ||
                                project.pluginManager.hasPlugin("com.android.library")
                        }.map { it.path }.toSet()
                    },
                )
                reportFile.set(layout.buildDirectory.file("reports/module-graph/report.txt"))
            }

            tasks.named("check").configure {
                dependsOn(verifyModuleGraph)
                dependsOn(gradle.includedBuild("build-logic").task(":test"))
            }
        }
    }
}
