package com.yusuaois.stillalive.buildlogic

import com.yusuaois.stillalive.buildlogic.guards.VerifyForbiddenApisTask
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.provider.Provider
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun VersionCatalog.versionOf(alias: String): String =
    findVersion(alias).orElseThrow { IllegalStateException("Version '$alias' missing in libs.versions.toml") }.requiredVersion

internal fun VersionCatalog.lib(alias: String): Provider<MinimalExternalModuleDependency> =
    findLibrary(alias).orElseThrow { IllegalStateException("Library '$alias' missing in libs.versions.toml") }

internal object BuildConfigValues {
    const val NAMESPACE_ROOT = "com.yusuaois.stillalive"
    val JAVA_VERSION: JavaVersion = JavaVersion.VERSION_17
    const val JAVA_RELEASE = 17
}

/** Adds the common JUnit 4 test dependencies and pins the test JVM's default locale to en-US. */
internal fun Project.addCommonTestDependencies() {
    dependencies.add("testImplementation", libs.lib("junit4"))
    dependencies.add("testImplementation", libs.lib("kotlin-test-junit"))
    dependencies.add("testImplementation", libs.lib("truth"))
    dependencies.add("testImplementation", libs.lib("kotlinx-coroutines-test"))
    dependencies.add("testImplementation", libs.lib("turbine"))
    tasks.withType(org.gradle.api.tasks.testing.Test::class.java).configureEach {
        systemProperty("user.language", "en")
        systemProperty("user.country", "US")
    }
}

/** Registers the forbidden-API scan (real time, notifications, sensors) and hooks it into `check`. */
internal fun Project.registerForbiddenApiCheck() {
    val verify = tasks.register<VerifyForbiddenApisTask>("verifyForbiddenApis") {
        group = "verification"
        description = "Fails on real-time, notification or sensor APIs outside their allowlist."
        modulePath.set(project.path)
        projectRelativePath.set(project.rootDir.toPath().relativize(project.projectDir.toPath()).toString().replace('\\', '/'))
        projectDirectory.set(project.layout.projectDirectory)
        sources.from(
            project.fileTree("src/main/kotlin") { include("**/*.kt") },
            project.fileTree("src/main/java") { include("**/*.kt", "**/*.java") },
        )
        reportFile.set(project.layout.buildDirectory.file("reports/forbidden-apis/report.txt"))
    }
    tasks.matching { it.name == "check" }.configureEach { dependsOn(verify) }
}
