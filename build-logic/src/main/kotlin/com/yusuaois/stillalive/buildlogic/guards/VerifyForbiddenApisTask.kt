package com.yusuaois.stillalive.buildlogic.guards

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SkipWhenEmpty
import org.gradle.api.tasks.TaskAction

/** Scans the main sources of one module with [ForbiddenApiScanner]. */
@CacheableTask
abstract class VerifyForbiddenApisTask : DefaultTask() {

    @get:InputFiles
    @get:SkipWhenEmpty
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    abstract val modulePath: Property<String>

    @get:Input
    abstract val projectRelativePath: Property<String>

    @get:Internal
    abstract val projectDirectory: DirectoryProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val projectDir = projectDirectory.get().asFile
        val prefix = projectRelativePath.get().trimEnd('/')
        val violations = sources.files.sorted().flatMap { file ->
            val relative = "$prefix/" + file.relativeTo(projectDir).invariantSeparatorsPath
            ForbiddenApiScanner.scan(modulePath.get(), relative, file.readText())
        }
        val report = reportFile.get().asFile
        report.parentFile.mkdirs()
        report.writeText(
            buildString {
                appendLine("Forbidden-API scan of ${modulePath.get()}: ${sources.files.size} files, ${violations.size} violations")
                violations.forEach { appendLine(it.toString()) }
            },
        )
        if (violations.isNotEmpty()) {
            throw GradleException("Forbidden APIs in ${modulePath.get()}:\n" + violations.joinToString("\n") { "  - $it" })
        }
    }
}
