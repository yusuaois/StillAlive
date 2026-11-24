package com.yusuaois.stillalive.buildlogic.guards

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ForbiddenApiScannerTest {

    private val featureFile = "feature/sedentary/src/main/kotlin/com/yusuaois/stillalive/feature/sedentary/Bout.kt"

    @Test
    fun `currentTimeMillis in a plugin is rejected`() {
        val source = """
            package x
            class Bout { fun start() = System.currentTimeMillis() }
        """.trimIndent()
        val violations = ForbiddenApiScanner.scan(":feature:sedentary", featureFile, source)
        assertThat(violations.map { it.ruleId }).containsExactly("current-time-millis")
        assertThat(violations.single().line).isEqualTo(2)
    }

    @Test
    fun `every real-time API is detected`() {
        val source = """
            val a = System.nanoTime()
            val b = Instant.now()
            val c = LocalDate.now(zone)
            val d = SystemClock.elapsedRealtime()
            fun e() { Thread.sleep(10) }
            suspend fun f() { delay(1000); withTimeout(5) { } }
            val g = java.util.Date()
            val h = TimeSource.Monotonic.markNow()
            val i = java.time.Clock.systemUTC()
        """.trimIndent()
        val ids = ForbiddenApiScanner.scan(":core:datahub", "core/datahub/src/main/kotlin/X.kt", source).map { it.ruleId }.toSet()
        assertThat(ids).containsExactly(
            "nano-time", "java-time-now", "android-system-clock", "thread-sleep", "coroutine-delay",
            "coroutine-timeout", "java-util-date", "kotlin-monotonic", "java-clock",
        )
    }

    @Test
    fun `the clock implementations are allowlisted`() {
        val file = ForbiddenApiRules.REAL_TIME_ALLOWLIST.first { it.endsWith("SystemClock.kt") }
        val source = "class SystemClock { fun now() = System.currentTimeMillis(); suspend fun w() = delay(1) }"
        assertThat(ForbiddenApiScanner.scan(":core:common", file, source)).isEmpty()
    }

    @Test
    fun `comments and string literals are ignored`() {
        val source = """
            // Never call System.currentTimeMillis() here.
            /* nor Thread.sleep(1) /* nested delay(1) */ still comment */
            /** KDoc: Instant.now() is forbidden */
            val text = "System.currentTimeMillis()"
            val raw = ${"\"\"\""}delay(1)${"\"\"\""}
            val c = '"'
        """.trimIndent()
        assertThat(ForbiddenApiScanner.scan(":core:model", "core/model/src/main/kotlin/X.kt", source)).isEmpty()
    }

    @Test
    fun `code inside string templates is still checked`() {
        val source = "val s = \"started at \${System.currentTimeMillis()}\""
        val violations = ForbiddenApiScanner.scan(":core:model", "core/model/src/main/kotlin/X.kt", source)
        assertThat(violations.map { it.ruleId }).containsExactly("current-time-millis")
    }

    @Test
    fun `notifications and sensors are confined to core platform`() {
        val source = "val nm = context.getSystemService(NotificationManager::class.java)\nval sm: SensorManager? = null"
        val elsewhere = ForbiddenApiScanner.scan(":feature:hydration", "feature/hydration/src/main/kotlin/X.kt", source)
        assertThat(elsewhere.map { it.ruleId }).containsExactly("notification-manager", "sensor-manager")
        val inPlatform = ForbiddenApiScanner.scan(":core:platform", "core/platform/src/main/kotlin/X.kt", source)
        assertThat(inPlatform).isEmpty()
    }

    @Test
    fun `dates name their locale`() {
        val source = """
            val a = DateTimeFormatter.ofPattern("EEE HH:mm")
            val b = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            val c = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
            val d = DateTimeFormatter.ofPattern("EEE", locale)
        """.trimIndent()
        val violations = ForbiddenApiScanner.scan(":app", "app/src/main/kotlin/X.kt", source)
        assertThat(violations.map { it.ruleId to it.line }).containsExactly("implicit-locale-date-pattern" to 1, "implicit-locale-localized-date" to 2)
        val formats = ForbiddenApiScanner.scan(":core:ui", "core/ui/src/main/kotlin/com/yusuaois/stillalive/core/ui/format/DateFormats.kt", source)
        assertThat(formats.map { it.ruleId }).containsExactly("implicit-locale-date-pattern")
    }

    @Test
    fun `built-in texts are translated, verbatim only for user content`() {
        val source = "val a = LocalizedText.verbatim(\"OK\")\nval b = LocalizedText.of(\"OK\", \"OK\", \"知道了\")"
        assertThat(ForbiddenApiScanner.scan(":feature:sedentary", featureFile, source).map { it.ruleId }).containsExactly("untranslated-text")
        assertThat(ForbiddenApiScanner.scan(":core:scripting", "core/scripting/src/main/kotlin/com/yusuaois/stillalive/core/scripting/ScriptPlugin.kt", source)).isEmpty()
        assertThat(ForbiddenApiScanner.scan(":core:testing", "core/testing/src/main/kotlin/X.kt", source)).isEmpty()
    }

    @Test
    fun `similar names do not trigger`() {
        val source = """
            val delayMillis = 5
            fun scheduleDelay(x: Int) = x
            val updated = Date(12L)
            val zone = clock.zone
        """.trimIndent()
        assertThat(ForbiddenApiScanner.scan(":core:notify", "core/notify/src/main/kotlin/X.kt", source)).isEmpty()
    }
}
