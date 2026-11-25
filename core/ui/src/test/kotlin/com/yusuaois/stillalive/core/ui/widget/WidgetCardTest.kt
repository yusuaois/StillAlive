package com.yusuaois.stillalive.core.ui.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.Bucket
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.data.FieldSpec
import com.yusuaois.stillalive.core.model.data.FieldType
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.data.StateSegment
import com.yusuaois.stillalive.core.model.data.StateValue
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.json.ModelJson
import com.yusuaois.stillalive.core.model.query.BucketValue
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.model.widget.ParsedWidget
import com.yusuaois.stillalive.core.model.widget.WidgetButton
import com.yusuaois.stillalive.core.model.widget.WidgetPresets
import com.yusuaois.stillalive.core.model.widget.WidgetSpec
import com.yusuaois.stillalive.core.model.widget.WidgetValidation
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en")
class WidgetCardTest {

    @get:Rule
    val compose = createComposeRule()

    private val zone = ZoneId.of("Europe/Berlin")
    private val nine = LocalDateTime.parse("2026-11-21T09:00").atZone(zone).toInstant().toEpochMilli()
    private val minute = 60_000L
    private val t = LocalizedText.verbatim("x")
    private val posture = StateDescriptor(
        StateId("core.activity.posture"), t, t,
        listOf(
            StateValue("SEDENTARY", LocalizedText.verbatim("Sedentary"), "1"), StateValue("STANDING", LocalizedText.verbatim("Standing"), "2"),
            StateValue("ACTIVE", LocalizedText.verbatim("Active"), "3"), StateValue("UNKNOWN", LocalizedText.verbatim("Unknown"), "neutral"),
        ),
        owner = PluginId.CORE,
    )

    private fun parsed(json: String): ParsedWidget {
        val spec = ModelJson.decodeFromString(WidgetSpec.serializer(), json)
        return (WidgetPresets.validate(spec) as WidgetValidation.Valid).widget
    }

    private fun show(body: WidgetBody, onAction: (WidgetButton) -> Unit = {}) {
        compose.setContent { MaterialTheme { WidgetCard("Title", body, zone, onAction = onAction) } }
    }

    @Test
    fun `an invalid spec renders an error card instead of crashing`() {
        val spec = ModelJson.decodeFromString(
            WidgetSpec.serializer(),
            """{"id":"broken","preset":"kpi","title":"Broken","bindings":{"value":{"metric":"demo.nope","range":"today","bucket":"hour"}},"options":{"colour":"red"}}""",
        )
        val result = WidgetPresets.validate(spec)
        assertThat(result).isInstanceOf(WidgetValidation.Invalid::class.java)
        show(WidgetBody.Invalid((result as WidgetValidation.Invalid).errors))

        compose.onNodeWithTag("widget_invalid").assertIsDisplayed()
        compose.onNodeWithText("This widget cannot be shown").assertIsDisplayed()
        compose.onNodeWithText("must not have a 'bucket'", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Unknown option 'colour'", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a failing data source renders a message`() {
        val widget = parsed("""{"id":"k","preset":"kpi","title":"K","bindings":{"value":{"metric":"demo.x","range":"today"}}}""")
        show(WidgetBody.Live(widget, WidgetState.Failed("store closed")))
        compose.onNodeWithTag("widget_failed").assertIsDisplayed()
        compose.onNodeWithText("store closed", substring = true).assertIsDisplayed()
    }

    @Test
    fun `kpi shows the value in the display unit and a coloured delta`() {
        val widget = parsed(
            """{"id":"k","preset":"kpi","title":"Sitting","bindings":{"value":{"metric":"demo.sitting","range":"today"}},
               "options":{"unit":"min","compareTo":"yesterday","better":"lower"}}""",
        )
        show(WidgetBody.Live(widget, WidgetState.Ready(WidgetData.Kpi("ms", 95.0 * minute, 83.0 * minute))))
        compose.onNodeWithTag("kpi_value").assertIsDisplayed()
        compose.onNodeWithText("95 min").assertIsDisplayed()
        compose.onNodeWithText("+12 min vs. yesterday", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("kpi_delta").assertContentDescriptionEquals("12 min more than yesterday")
    }

    @Test
    fun `progress shows value, goal, share and an over-limit cue`() {
        val widget = parsed(
            """{"id":"p","preset":"progress","title":"Bout","bindings":{"value":{"metric":"demo.bout","range":"today","agg":"last"}},
               "options":{"goal":45,"unit":"min","better":"lower"}}""",
        )
        show(WidgetBody.Live(widget, WidgetState.Ready(WidgetData.Progress("ms", 50.0 * minute, 45.0 * minute))))
        compose.onNodeWithText("50 min").assertIsDisplayed()
        compose.onNodeWithText("of 45 min").assertIsDisplayed()
        compose.onNodeWithText("111 %").assertIsDisplayed()
        compose.onNodeWithText("Over the limit").assertIsDisplayed()
    }

    @Test
    fun `status shows label, duration and confidence`() {
        val widget = parsed("""{"id":"s","preset":"status","title":"Now","bindings":{"value":{"state":"core.activity.posture"}}}""")
        show(WidgetBody.Live(widget, WidgetState.Ready(WidgetData.Status(posture, "SEDENTARY", nine, 0.92f, LocalizedText.verbatim("Sitting"), true, nine + 12 * minute))))
        compose.onNodeWithText("Sedentary").assertIsDisplayed()
        compose.onNodeWithText("Sitting · for 12 min").assertIsDisplayed()
        compose.onNodeWithText("Confidence 92 %").assertIsDisplayed()
    }

    @Test
    fun `countdown, list and actions`() {
        val countdown = parsed("""{"id":"c","preset":"countdown","title":"Next","bindings":{"target":{"metric":"demo.next","range":"today","agg":"last"}}}""")
        show(WidgetBody.Live(countdown, WidgetState.Ready(WidgetData.Countdown(nine + 23 * minute, nine))))
        compose.onNodeWithText("in 23 min").assertIsDisplayed()
        compose.onNodeWithText("at 09:23").assertIsDisplayed()
    }

    @Test
    fun `list shows the newest events with their numeric fields`() {
        val list = parsed("""{"id":"l","preset":"list","title":"Drinks","bindings":{"events":{"events":"demo.intake"}}}""")
        val type = EventType("demo.intake")
        val descriptor = EventDescriptor(type, LocalizedText.verbatim("Drink"), t, listOf(FieldSpec("ml", FieldType.INT, "ml"), FieldSpec("source", FieldType.STRING)), PluginId("demo"))
        val event = Event(1, type, nine + 5 * minute, PluginId("demo"), buildJsonObject { put("ml", 250); put("source", "WIDGET") })
        show(WidgetBody.Live(list, WidgetState.Ready(WidgetData.EventList(listOf(event), mapOf(type to descriptor)))))
        compose.onNodeWithText("09:05").assertIsDisplayed()
        compose.onNodeWithText("Drink").assertIsDisplayed()
        compose.onNodeWithText("250 ml").assertIsDisplayed()
    }

    @Test
    fun `action buttons call back with their action and arguments`() {
        val widget = parsed(
            """{"id":"a","preset":"actions","title":"Quick add","options":{"buttons":[{"label":"+150 ml","action":"intake","args":{"ml":150}},{"label":"+250 ml","action":"intake","args":{"ml":250}}]}}""",
        )
        var clicked: WidgetButton? = null
        show(WidgetBody.Live(widget, WidgetState.Ready(WidgetData.Actions(widget.options.buttons)))) { clicked = it }
        compose.onNodeWithText("+250 ml").performClick()
        assertThat(clicked?.action).isEqualTo("intake")
        assertThat(clicked?.args?.get("ml")).isEqualTo(JsonPrimitive(250))
    }

    @Test
    fun `bar chart lists its values for screen readers`() {
        val bar = parsed("""{"id":"b","preset":"bar","title":"Week","bindings":{"series":{"metric":"demo.sitting","range":"days:7","bucket":"day"}},"options":{"unit":"h"}}""")
        val day = 86_400_000L
        val buckets = (0 until 7).map { BucketValue(nine - (6 - it) * day, nine - (5 - it) * day, (it + 1) * 3_600_000.0) }
        show(WidgetBody.Live(bar, WidgetState.Ready(WidgetData.Series("ms", Bucket.DAY, listOf(SeriesLine(LocalizedText.verbatim("Sitting"), buckets))))))
        compose.onNodeWithContentDescription("Sat: 7 h", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Sun: 1 h", substring = true).assertIsDisplayed()
    }

    @Test
    fun `line chart shows a legend from two series on`() {
        val line = parsed(
            """{"id":"l","preset":"line","title":"Hours","bindings":{"series":[{"metric":"demo.sitting","range":"today","bucket":"hour"},{"metric":"demo.active","range":"today","bucket":"hour"}]}}""",
        )
        val hours = (0 until 4).map { BucketValue(nine + it * 3_600_000L, nine + (it + 1) * 3_600_000L, it * 600_000.0) }
        val data = WidgetData.Series("ms", Bucket.HOUR, listOf(SeriesLine(LocalizedText.verbatim("Sitting"), hours), SeriesLine(LocalizedText.verbatim("Active"), hours.map { it.copy(value = null) })))
        show(WidgetBody.Live(line, WidgetState.Ready(data)))
        compose.onNodeWithText("Sitting").assertIsDisplayed()
        compose.onNodeWithText("Active").assertIsDisplayed()
    }

    @Test
    fun `timeline shows the time per posture in its legend`() {
        val timeline = parsed("""{"id":"t","preset":"timeline","title":"Today","bindings":{"value":{"state":"core.activity.posture","range":"today"}}}""")
        val state = StateId("core.activity.posture")
        val segments = listOf(
            StateSegment(state, "SEDENTARY", nine, nine + 50 * minute), StateSegment(state, "ACTIVE", nine + 50 * minute, nine + 60 * minute),
            StateSegment(state, "UNKNOWN", nine + 60 * minute, nine + 62 * minute), StateSegment(state, "STANDING", nine + 62 * minute, null),
        )
        show(WidgetBody.Live(timeline, WidgetState.Ready(WidgetData.Timeline(posture, nine - 9 * 3_600_000, nine + 70 * minute, segments, nine + 70 * minute))))
        compose.onNodeWithText("Sedentary 50 min").assertIsDisplayed()
        compose.onNodeWithText("Active 10 min").assertIsDisplayed()
        compose.onNodeWithText("Standing 8 min").assertIsDisplayed()
        compose.onNodeWithText("Unknown 2 min").assertIsDisplayed()
    }
}
