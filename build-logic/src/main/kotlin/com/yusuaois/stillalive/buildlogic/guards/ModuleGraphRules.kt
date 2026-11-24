package com.yusuaois.stillalive.buildlogic.guards

/**
 * Allowed project dependencies between modules. Plugins see only the plugin API, the model and the UI kit, never
 * each other; JVM modules never depend on Android modules; `:core:testing` only in test scopes.
 */
object ModuleGraphRules {

    enum class Scope { MAIN, TEST }

    data class Edge(val from: String, val scope: Scope, val to: String) {
        fun encode(): String = "$from|$scope|$to"

        companion object {
            fun decode(value: String): Edge {
                val (from, scope, to) = value.split('|')
                return Edge(from, Scope.valueOf(scope), to)
            }
        }
    }

    const val TESTING = ":core:testing"
    const val APP = ":app"
    private const val FEATURE_PREFIX = ":feature:"

    val FEATURE_ALLOWED: Set<String> = setOf(":core:plugin-api", ":core:model", ":core:ui")

    private val JVM_CORE = setOf(
        ":core:model", ":core:common", ":core:plugin-api", ":core:ml", ":core:sensing", ":core:datahub",
        ":core:notify", ":core:plugin-host", ":core:scripting", ":core:runtime",
    )

    val ALLOWED_MAIN: Map<String, Set<String>> = mapOf(
        ":core:model" to emptySet(),
        ":core:common" to setOf(":core:model"),
        ":core:plugin-api" to setOf(":core:model"),
        ":core:ml" to setOf(":core:model", ":core:common"),
        ":core:sensing" to setOf(":core:model", ":core:common", ":core:ml"),
        ":core:datahub" to setOf(":core:model", ":core:common", ":core:plugin-api"),
        ":core:notify" to setOf(":core:model", ":core:common", ":core:plugin-api", ":core:datahub"),
        ":core:plugin-host" to setOf(":core:model", ":core:common", ":core:plugin-api", ":core:datahub", ":core:notify"),
        ":core:scripting" to setOf(":core:model", ":core:common", ":core:plugin-api"),
        ":core:runtime" to setOf(
            ":core:model", ":core:common", ":core:plugin-api", ":core:ml", ":core:sensing", ":core:datahub",
            ":core:notify", ":core:plugin-host", ":core:scripting",
        ),
        TESTING to JVM_CORE,
        ":core:database" to setOf(
            ":core:model", ":core:common", ":core:plugin-api", ":core:datahub", ":core:notify", ":core:plugin-host",
            ":core:scripting", ":core:runtime",
        ),
        ":core:permissions" to setOf(":core:model", ":core:common"),
        ":core:platform" to setOf(
            ":core:model", ":core:common", ":core:plugin-api", ":core:sensing", ":core:datahub", ":core:notify",
            ":core:runtime", ":core:permissions",
        ),
        ":core:ui" to setOf(":core:model", ":core:common", ":core:plugin-api"),
    )

    /** Returns one human-readable message per violated rule; empty when the graph is valid. */
    fun check(edges: Collection<Edge>, androidModules: Set<String>): List<String> {
        val violations = mutableListOf<String>()
        for (edge in edges.distinct().sortedBy { it.encode() }) {
            val (from, scope, to) = edge
            if (from == to) continue
            val where = "$from -> $to (${scope.name.lowercase()})"

            if (to == TESTING && scope == Scope.MAIN) {
                violations += "R4 $where: $TESTING may only be used in test configurations."
            }
            if (from !in androidModules && to in androidModules) {
                violations += "R2 $where: a JVM module must not depend on an Android module."
            }
            when {
                from == APP -> Unit
                from.startsWith(FEATURE_PREFIX) -> {
                    if (to.startsWith(FEATURE_PREFIX)) {
                        violations += "R1 $where: plugins must not depend on each other."
                    } else {
                        val allowed = if (scope == Scope.MAIN) FEATURE_ALLOWED else FEATURE_ALLOWED + TESTING
                        if (to !in allowed) {
                            violations += "R1 $where: a plugin may only depend on ${FEATURE_ALLOWED.sorted()}."
                        }
                    }
                }
                else -> {
                    val allowedMain = ALLOWED_MAIN[from]
                    if (allowedMain == null) {
                        violations += "R0 $where: unknown module $from — add it to ModuleGraphRules (architecture change)."
                    } else {
                        val allowed = if (scope == Scope.MAIN) allowedMain else allowedMain + TESTING
                        if (to !in allowed && to != TESTING) {
                            violations += "R5 $where: not an allowed dependency of $from (allowed: ${allowedMain.sorted()})."
                        }
                    }
                }
            }
        }
        return violations.distinct()
    }

    /** Maps a Gradle configuration name to a scope; `null` for configurations that are not dependency declarations. */
    fun scopeOf(configurationName: String): Scope? {
        val declaring = listOf("Implementation", "Api", "CompileOnly", "RuntimeOnly", "CompileOnlyApi")
        val base = setOf("implementation", "api", "compileOnly", "runtimeOnly", "compileOnlyApi")
        val isDeclaring = configurationName in base || declaring.any { configurationName.endsWith(it) }
        if (!isDeclaring) return null
        val isTest = configurationName.startsWith("test") || configurationName.startsWith("androidTest")
        return if (isTest) Scope.TEST else Scope.MAIN
    }
}
