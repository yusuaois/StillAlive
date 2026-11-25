package com.yusuaois.stillalive

import com.google.common.truth.Truth.assertWithMessage
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.permissions.AndroidPermissionManager
import com.yusuaois.stillalive.core.platform.notify.AndroidNotificationPresenter
import com.yusuaois.stillalive.core.runtime.CoreCatalog
import com.yusuaois.stillalive.core.runtime.CoreCategories
import com.yusuaois.stillalive.core.runtime.CoreSettings
import com.yusuaois.stillalive.core.runtime.DashboardService
import com.yusuaois.stillalive.core.runtime.RuntimeSession
import com.yusuaois.stillalive.core.sensing.pipeline.CalibrationProtocol
import com.yusuaois.stillalive.feature.activity.ActivityPluginFactory
import com.yusuaois.stillalive.feature.export.ExportPluginFactory
import com.yusuaois.stillalive.feature.hydration.AdaptiveTiming
import com.yusuaois.stillalive.feature.hydration.HydrationConfig
import com.yusuaois.stillalive.feature.hydration.HydrationManifest
import com.yusuaois.stillalive.feature.hydration.HydrationPluginFactory
import com.yusuaois.stillalive.feature.safety.SafetyManifest
import com.yusuaois.stillalive.feature.safety.SafetyPluginFactory
import com.yusuaois.stillalive.feature.sedentary.SedentaryPluginFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Every UI text exists in English, German and Chinese: the string resources of `:app`, `:core:ui` and `:core:platform`
 * (with the same placeholders), the built-in `LocalizedText`s and the texts in the bundled assets.
 */
class TranslationCompletenessTest {

    private val main = File(requireNotNull(System.getProperty("stillalive.assetsDir"))).parentFile
    private val resourceDirs = mapOf(
        ":app" to File(main, "res"),
        ":core:ui" to File(main, "../../../core/ui/src/main/res"),
        ":core:platform" to File(main, "../../../core/platform/src/main/res"),
    )
    private val translations = listOf("values-de", "values-zh-rCN")
    private val placeholder = Regex("""%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[sdfx%]""")

    @Test
    fun `every string resource exists in German and Chinese with the same placeholders`() {
        val problems = mutableListOf<String>()
        resourceDirs.forEach { (module, res) ->
            val english = texts(File(res, "values/strings.xml"))
            check(english.isNotEmpty()) { "no strings in $res" }
            translations.forEach { folder ->
                val other = texts(File(res, "$folder/strings.xml"))
                english.forEach { (name, en) ->
                    val tr = other[name]
                    when {
                        tr == null -> problems += "$module $folder: missing $name"
                        tr.any { it.isBlank() } -> problems += "$module $folder: empty $name"
                        tr.any { placeholders(it) != placeholders(en.first()) } -> problems += "$module $folder: placeholders of $name differ"
                    }
                }
                (other.keys - english.keys).forEach { problems += "$module $folder: $it is not in values/" }
            }
        }
        assertWithMessage(problems.joinToString("\n")).that(problems).isEmpty()
    }

    @Test
    fun `every built-in LocalizedText has English, German and Chinese`() {
        val roots: Map<String, Any> = mapOf(
            "plugins" to listOf(SedentaryPluginFactory, HydrationPluginFactory, ActivityPluginFactory, ExportPluginFactory(), SafetyPluginFactory).map { it.manifest },
            "safety widgets" to listOf(SafetyManifest.statusWidget, SafetyManifest.pauseWidget),
            "hydration quick add" to HydrationManifest.quickAddWidget(HydrationConfig()),
            "hydration situations" to AdaptiveTiming.SITUATIONS.map { it.label },
            "core catalog" to listOf(CoreCatalog.metrics, CoreCatalog.states, CoreCatalog.events, CoreCatalog.streams),
            "core categories" to CoreCategories.ALL,
            "core settings" to listOf(CoreSettings.schema, CoreSettings.recognitionSchema),
            "core widgets" to DashboardService.CORE_WIDGETS,
            "core channels" to AndroidNotificationPresenter.CORE_CHANNELS,
            "permission rationales" to AndroidPermissionManager.RATIONALES,
            "calibration" to CalibrationProtocol.protocol,
            "demo label" to RuntimeSession.DEMO_DATA,
        )
        val problems = mutableListOf<String>()
        var checked = 0
        val seen = IdentityHashMap<Any, Unit>()
        fun visit(value: Any?, path: String) {
            if (value == null || value is String || value is Number || value is Boolean || value is Char) return
            if (seen.put(value, Unit) != null) return
            when (value) {
                is LocalizedText -> { checked++; missing(value.values, path)?.let(problems::add) }
                is JsonElement -> visitJson(value, path) { m, p -> checked++; missing(m, p)?.let(problems::add) }
                is Map<*, *> -> value.forEach { (k, v) -> visit(k, "$path[$k]"); visit(v, "$path[$k]") }
                is Iterable<*> -> value.forEachIndexed { i, v -> visit(v, "$path[$i]") }
                is Array<*> -> value.forEachIndexed { i, v -> visit(v, "$path[$i]") }
                is Pair<*, *> -> { visit(value.first, path); visit(value.second, path) }
                else -> if (value.javaClass.name.startsWith("com.yusuaois.")) visitFields(value, path, ::visit)
            }
        }
        roots.forEach { (name, root) -> visit(root, name) }
        assertWithMessage("too few texts found ($checked): the walk is broken").that(checked).isGreaterThan(300)
        assertWithMessage(problems.joinToString("\n")).that(problems).isEmpty()
    }

    @Test
    fun `every text in the bundled assets has English, German and Chinese`() {
        val assets = File(requireNotNull(System.getProperty("stillalive.assetsDir")))
        val problems = mutableListOf<String>()
        val json = (File(assets, "protocols").listFiles().orEmpty().toList() + File(assets, "replay/scenarios").listFiles().orEmpty().toList())
            .filter { it.extension == "json" }
        check(json.size >= 8) { "assets not found in $assets" }
        json.forEach { file ->
            visitJson(Json.parseToJsonElement(file.readText()), file.name) { m, p -> missing(m, p)?.let(problems::add) }
        }
        val scripts = File(assets, "scripts").listFiles().orEmpty().filter { it.extension == "js" }
        check(scripts.size >= 3) { "sample scripts not found" }
        scripts.forEach { file ->
            val text = file.readText()
            val en = Regex("""(?<![\w.])en\s*:""").findAll(text).count()
            val de = Regex("""(?<![\w.])de\s*:""").findAll(text).count()
            val zh = Regex("""(?<![\w.])zh\s*:""").findAll(text).count()
            if (en != de || en != zh) problems += "${file.name}: $en en, $de de, $zh zh"
        }
        assertWithMessage(problems.joinToString("\n")).that(problems).isEmpty()
    }

    private fun missing(values: Map<String, *>, path: String): String? {
        val absent = LocalizedText.LANGUAGES.filter { (values[it] as? String).isNullOrBlank() }
        return if (absent.isEmpty()) null else "$path: no ${absent.joinToString()} in $values"
    }

    /** JSON objects with an `en` text are LocalizedText (widget labels, asset texts); everything else is searched. */
    private fun visitJson(e: JsonElement, path: String, onText: (Map<String, String?>, String) -> Unit) {
        when (e) {
            is JsonObject -> {
                val en = e["en"]
                if (en is JsonPrimitive && en.isString) {
                    onText(e.mapValues { (it.value as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }, path)
                } else {
                    e.forEach { (k, v) -> visitJson(v, "$path.$k", onText) }
                }
            }
            is JsonArray -> e.forEachIndexed { i, v -> visitJson(v, "$path[$i]", onText) }
            is JsonPrimitive -> Unit
        }
    }

    private fun texts(file: File): Map<String, List<String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val out = linkedMapOf<String, List<String>>()
        val nodes = doc.documentElement.childNodes
        for (i in 0 until nodes.length) {
            val e = nodes.item(i) as? Element ?: continue
            if (e.getAttribute("translatable") == "false") continue
            when (e.tagName) {
                "string" -> out[e.getAttribute("name")] = listOf(e.textContent)
                "plurals" -> {
                    val items = e.getElementsByTagName("item")
                    out[e.getAttribute("name")] = (0 until items.length).map { items.item(it).textContent }
                }
            }
        }
        return out
    }

    private fun placeholders(s: String): Set<String> = placeholder.findAll(s).map { it.value }.toSet()

    private companion object {
        /** The instance fields of [value] and its superclasses inside the app's packages. */
        fun visitFields(value: Any, path: String, visit: (Any?, String) -> Unit) {
            var c: Class<*>? = value.javaClass
            while (c != null && c.name.startsWith("com.yusuaois.")) {
                c.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.forEach { f ->
                    f.isAccessible = true
                    visit(f.get(value), "$path.${f.name}")
                }
                c = c.superclass
            }
        }
    }
}
