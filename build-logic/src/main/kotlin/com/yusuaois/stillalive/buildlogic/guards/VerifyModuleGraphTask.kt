package com.yusuaois.stillalive.buildlogic.guards

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

/** Checks all declared project dependencies against [ModuleGraphRules]. */
@CacheableTask
abstract class VerifyModuleGraphTask : DefaultTask() {

    @get:Input
    abstract val edges: ListProperty<String>

    @get:Input
    abstract val androidModules: SetProperty<String>

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val decoded = edges.get().map(ModuleGraphRules.Edge::decode)
        val violations = ModuleGraphRules.check(decoded, androidModules.get())
        val report = reportFile.get().asFile
        report.parentFile.mkdirs()
        report.writeText(
            buildString {
                appendLine("Module graph: ${decoded.size} edges, ${violations.size} violations")
                decoded.sortedBy { it.encode() }.forEach { appendLine("  ${it.from} -> ${it.to} [${it.scope}]") }
                violations.forEach { appendLine("VIOLATION $it") }
            },
        )
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Module dependency rules violated (docs/architecture.md):\n" + violations.joinToString("\n") { "  - $it" },
            )
        }
    }
}
