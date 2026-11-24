package com.yusuaois.stillalive.buildlogic.guards

/** A source pattern that is forbidden outside an allowlist. */
data class ForbiddenApiRule(
    val id: String,
    val pattern: Regex,
    val message: String,
    val allowedModules: Set<String> = emptySet(),
    val allowedFiles: Set<String> = emptySet(),
)

data class ForbiddenApiViolation(val file: String, val line: Int, val ruleId: String, val code: String, val message: String) {
    override fun toString(): String = "$file:$line [$ruleId] $message — `$code`"
}

/**
 * Forbidden-API rules: time only from the injected Clock, notifications only through the ReminderEngine, sensors
 * only in `:core:platform`, explicit locales for dates, translated built-in texts. Allowlists name the exceptions.
 */
object ForbiddenApiRules {

    private const val COMMON_TIME = "core/common/src/main/kotlin/com/yusuaois/stillalive/core/common/time"

    val REAL_TIME_ALLOWLIST: Set<String> = setOf(
        "$COMMON_TIME/SystemClock.kt",
        "$COMMON_TIME/SystemWallTimeSource.kt",
        "core/platform/src/main/kotlin/com/yusuaois/stillalive/core/platform/time/BootClock.kt",
    )

    val VERBATIM_ALLOWLIST: Set<String> = setOf(
        "core/model/src/main/kotlin/com/yusuaois/stillalive/core/model/text/LocalizedText.kt",
        "core/scripting/src/main/kotlin/com/yusuaois/stillalive/core/scripting/ScriptManifest.kt",
        "core/scripting/src/main/kotlin/com/yusuaois/stillalive/core/scripting/ScriptPlugin.kt",
        "app/src/main/kotlin/com/yusuaois/stillalive/ui/home/AddWidgetScreen.kt",
        "app/src/main/kotlin/com/yusuaois/stillalive/ui/export/ExportScreen.kt",
        "core/ui/src/main/kotlin/com/yusuaois/stillalive/core/ui/widget/WidgetResolver.kt",
        "core/ui/src/main/kotlin/com/yusuaois/stillalive/core/ui/widget/InteractiveBodies.kt",
    )

    private const val TIME_MESSAGE = "Real time is forbidden here: use the injected Clock (domain time) or WallTimeSource (infrastructure)."

    val RULES: List<ForbiddenApiRule> = listOf(
        ForbiddenApiRule("current-time-millis", Regex("""\bSystem\s*\.\s*currentTimeMillis\s*\("""), TIME_MESSAGE, allowedFiles = REAL_TIME_ALLOWLIST),
        ForbiddenApiRule("nano-time", Regex("""\bSystem\s*\.\s*nanoTime\s*\("""), TIME_MESSAGE, allowedFiles = REAL_TIME_ALLOWLIST),
        ForbiddenApiRule(
            "java-time-now",
            Regex("""\b(Instant|LocalDate|LocalDateTime|LocalTime|ZonedDateTime|OffsetDateTime|OffsetTime|Year|YearMonth|MonthDay)\s*\.\s*now\s*\("""),
            TIME_MESSAGE,
            allowedFiles = REAL_TIME_ALLOWLIST,
        ),
        ForbiddenApiRule("java-clock", Regex("""\bClock\s*\.\s*(systemUTC|systemDefaultZone|system)\s*\("""), TIME_MESSAGE, allowedFiles = REAL_TIME_ALLOWLIST),
        ForbiddenApiRule(
            "android-system-clock",
            Regex("""\bSystemClock\s*\.\s*(elapsedRealtime|elapsedRealtimeNanos|uptimeMillis|uptimeNanos|currentThreadTimeMillis|currentNetworkTimeClock|currentGnssTimeClock|sleep)\b"""),
            TIME_MESSAGE,
            allowedFiles = REAL_TIME_ALLOWLIST,
        ),
        ForbiddenApiRule("thread-sleep", Regex("""\bThread\s*\.\s*sleep\s*\("""), TIME_MESSAGE, allowedFiles = REAL_TIME_ALLOWLIST),
        ForbiddenApiRule("coroutine-delay", Regex("""\bdelay\s*\("""), TIME_MESSAGE, allowedFiles = REAL_TIME_ALLOWLIST),
        ForbiddenApiRule("coroutine-timeout", Regex("""\bwithTimeout(OrNull)?\s*\("""), TIME_MESSAGE, allowedFiles = REAL_TIME_ALLOWLIST),
        ForbiddenApiRule("java-util-date", Regex("""\bDate\s*\(\s*\)"""), TIME_MESSAGE, allowedFiles = REAL_TIME_ALLOWLIST),
        ForbiddenApiRule("kotlin-monotonic", Regex("""\bTimeSource\s*\.\s*Monotonic\b"""), TIME_MESSAGE, allowedFiles = REAL_TIME_ALLOWLIST),
        ForbiddenApiRule(
            "notification-manager",
            Regex("""\b(NotificationManager|NotificationManagerCompat)\b"""),
            "Notifications may only be posted by the ReminderEngine's presenter in :core:platform.",
            allowedModules = setOf(":core:platform"),
        ),
        // String literals are blanked before matching, so `ofPattern(  )` is a call with a pattern and no locale.
        ForbiddenApiRule(
            "implicit-locale-date-pattern",
            Regex("""\bofPattern\s*\(\s*\)"""),
            "Name the locale of a date pattern: DateFormats for words (weekdays, months), Locale.ROOT for digits only.",
        ),
        ForbiddenApiRule(
            "implicit-locale-localized-date",
            Regex("""\bofLocalized(Date|Time|DateTime)\s*\("""),
            "Localized date styles use the default locale: use DateFormats, which passes the app's locale.",
            allowedFiles = setOf("core/ui/src/main/kotlin/com/yusuaois/stillalive/core/ui/format/DateFormats.kt"),
        ),
        ForbiddenApiRule(
            "untranslated-text",
            Regex("""\bLocalizedText\s*\.\s*verbatim\s*\("""),
            "Built-in texts need all UI languages: LocalizedText.of(en, de, zh). verbatim() only for user or script content.",
            allowedModules = setOf(":core:testing"),
            allowedFiles = VERBATIM_ALLOWLIST,
        ),
        ForbiddenApiRule(
            "sensor-manager",
            Regex("""\bSensorManager\b"""),
            "Sensors are read only by AndroidSensorSource in :core:platform.",
            allowedModules = setOf(":core:platform"),
        ),
    )
}

object ForbiddenApiScanner {

    fun scan(
        modulePath: String,
        relativeFile: String,
        source: String,
        rules: List<ForbiddenApiRule> = ForbiddenApiRules.RULES,
    ): List<ForbiddenApiViolation> {
        val applicable = rules.filter { modulePath !in it.allowedModules && relativeFile !in it.allowedFiles }
        if (applicable.isEmpty()) return emptyList()
        val code = stripCommentsAndStrings(source)
        val originalLines = source.lines()
        val violations = mutableListOf<ForbiddenApiViolation>()
        code.lines().forEachIndexed { index, line ->
            for (rule in applicable) {
                if (rule.pattern.containsMatchIn(line)) {
                    val snippet = originalLines.getOrElse(index) { line }.trim()
                    violations += ForbiddenApiViolation(relativeFile, index + 1, rule.id, snippet, rule.message)
                }
            }
        }
        return violations
    }

    /**
     * Replaces comments (line, block, nested block), string/char literals and backtick identifiers with spaces,
     * keeping line breaks, so that documentation that *mentions* a forbidden API does not trigger the check.
     * Code inside string templates (`${'$'}{…}`) is kept and therefore still checked.
     */
    fun stripCommentsAndStrings(source: String): String = Stripper(source).run()

    private class Stripper(private val s: String) {
        private val out = StringBuilder(s.length)
        private var i = 0

        fun run(): String {
            code(stopAtClosingBrace = false)
            return out.toString()
        }

        private fun blank() {
            val c = s[i]
            out.append(if (c == '\n' || c == '\r') c else ' ')
            i++
        }

        private fun keep() {
            out.append(s[i])
            i++
        }

        /** Copies code; inside a template it stops after the brace that closes `${`. */
        private fun code(stopAtClosingBrace: Boolean) {
            var depth = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    s.startsWith("//", i) -> while (i < s.length && s[i] != '\n') blank()
                    s.startsWith("/*", i) -> blockComment()
                    s.startsWith("\"\"\"", i) -> string(raw = true)
                    c == '"' -> string(raw = false)
                    c == '\'' -> charLiteral()
                    c == '`' -> { blank(); while (i < s.length && s[i] != '`' && s[i] != '\n') blank(); if (i < s.length && s[i] == '`') blank() }
                    c == '{' -> { depth++; keep() }
                    c == '}' -> {
                        if (stopAtClosingBrace && depth == 0) { keep(); return }
                        depth--; keep()
                    }
                    else -> keep()
                }
            }
        }

        private fun blockComment() {
            var depth = 0
            while (i < s.length) {
                when {
                    s.startsWith("/*", i) -> { depth++; blank(); blank() }
                    s.startsWith("*/", i) -> { depth--; blank(); blank(); if (depth == 0) return }
                    else -> blank()
                }
            }
        }

        private fun string(raw: Boolean) {
            val delimiter = if (raw) "\"\"\"" else "\""
            repeat(delimiter.length) { blank() }
            while (i < s.length) {
                when {
                    s.startsWith(delimiter, i) -> { repeat(delimiter.length) { blank() }; return }
                    !raw && s[i] == '\n' -> return
                    !raw && s[i] == '\\' && i + 1 < s.length -> { blank(); blank() }
                    s.startsWith("\${", i) -> { keep(); keep(); code(stopAtClosingBrace = true) }
                    else -> blank()
                }
            }
        }

        private fun charLiteral() {
            blank()
            while (i < s.length && s[i] != '\'' && s[i] != '\n') {
                if (s[i] == '\\' && i + 1 < s.length) blank()
                blank()
            }
            if (i < s.length && s[i] == '\'') blank()
        }
    }
}
