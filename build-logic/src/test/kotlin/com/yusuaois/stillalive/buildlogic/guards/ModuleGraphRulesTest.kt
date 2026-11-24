package com.yusuaois.stillalive.buildlogic.guards

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.buildlogic.guards.ModuleGraphRules.Edge
import com.yusuaois.stillalive.buildlogic.guards.ModuleGraphRules.Scope.MAIN
import com.yusuaois.stillalive.buildlogic.guards.ModuleGraphRules.Scope.TEST
import org.junit.Test

class ModuleGraphRulesTest {

    private val android = setOf(":app", ":core:database", ":core:permissions", ":core:platform", ":core:ui")

    private val validGraph = listOf(
        Edge(":core:common", MAIN, ":core:model"),
        Edge(":core:plugin-api", MAIN, ":core:model"),
        Edge(":core:runtime", MAIN, ":core:plugin-host"),
        Edge(":core:runtime", TEST, ":core:testing"),
        Edge(":core:testing", MAIN, ":core:runtime"),
        Edge(":feature:sedentary", MAIN, ":core:plugin-api"),
        Edge(":feature:sedentary", MAIN, ":core:model"),
        Edge(":feature:sedentary", TEST, ":core:testing"),
        Edge(":core:platform", MAIN, ":core:runtime"),
        Edge(":app", MAIN, ":core:platform"),
        Edge(":app", MAIN, ":feature:sedentary"),
    )

    @Test
    fun `the intended architecture passes`() {
        assertThat(ModuleGraphRules.check(validGraph, android)).isEmpty()
    }

    @Test
    fun `a feature depending on a core implementation module is rejected`() {
        val violations = ModuleGraphRules.check(validGraph + Edge(":feature:sedentary", MAIN, ":core:datahub"), android)
        assertThat(violations).hasSize(1)
        assertThat(violations.single()).startsWith("R1 :feature:sedentary -> :core:datahub")
    }

    @Test
    fun `plugins must not depend on each other`() {
        val violations = ModuleGraphRules.check(listOf(Edge(":feature:hydration", MAIN, ":feature:sedentary")), android)
        assertThat(violations.single()).contains("plugins must not depend on each other")
    }

    @Test
    fun `a JVM module must not depend on an Android module`() {
        val violations = ModuleGraphRules.check(listOf(Edge(":core:runtime", MAIN, ":core:database")), android)
        assertThat(violations.any { it.startsWith("R2") }).isTrue()
    }

    @Test
    fun `core testing is test scope only`() {
        val violations = ModuleGraphRules.check(listOf(Edge(":core:runtime", MAIN, ":core:testing")), android)
        assertThat(violations.single()).startsWith("R4")
    }

    @Test
    fun `a dependency that is not in the architecture is rejected`() {
        val violations = ModuleGraphRules.check(listOf(Edge(":core:model", MAIN, ":core:common")), android)
        assertThat(violations.single()).startsWith("R5 :core:model -> :core:common")
    }

    @Test
    fun `unknown modules must be registered`() {
        val violations = ModuleGraphRules.check(listOf(Edge(":core:mystery", MAIN, ":core:model")), android)
        assertThat(violations.single()).startsWith("R0")
    }

    @Test
    fun `configuration names map to scopes`() {
        assertThat(ModuleGraphRules.scopeOf("implementation")).isEqualTo(MAIN)
        assertThat(ModuleGraphRules.scopeOf("api")).isEqualTo(MAIN)
        assertThat(ModuleGraphRules.scopeOf("debugImplementation")).isEqualTo(MAIN)
        assertThat(ModuleGraphRules.scopeOf("testImplementation")).isEqualTo(TEST)
        assertThat(ModuleGraphRules.scopeOf("androidTestImplementation")).isEqualTo(TEST)
        assertThat(ModuleGraphRules.scopeOf("ksp")).isNull()
        assertThat(ModuleGraphRules.scopeOf("kotlinCompilerPluginClasspath")).isNull()
    }

    @Test
    fun `edges survive encoding`() {
        val edge = Edge(":core:ui", TEST, ":core:testing")
        assertThat(Edge.decode(edge.encode())).isEqualTo(edge)
    }
}
