package com.yusuaois.stillalive.core.model.widget

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.Bucket
import com.yusuaois.stillalive.core.model.data.EventDescriptor
import com.yusuaois.stillalive.core.model.data.FieldSpec
import com.yusuaois.stillalive.core.model.data.FieldType
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.Resolution
import com.yusuaois.stillalive.core.model.data.StateDescriptor
import com.yusuaois.stillalive.core.model.data.StateValue
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.data.ValueType
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.json.ModelJson
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import org.junit.Test

class WidgetValidationTest {

    private val t = LocalizedText.verbatim("x")
    private val sitting = MetricDescriptor(
        MetricId("demo.sitting_time"), t, t, Units.MILLISECOND, ValueType.DURATION, setOf(Aggregation.SUM), Aggregation.SUM,
        Resolution.Exact, MetricSource.TimeInState(StateId("core.activity.posture"), setOf("SEDENTARY")), PluginId("demo"),
    )
    private val active = sitting.copy(id = MetricId("demo.active_time"))
    private val intake = MetricDescriptor(
        MetricId("demo.intake"), t, t, Units.MILLILITRE, ValueType.GAUGE, Aggregation.entries.toSet(), Aggregation.SUM,
        Resolution.PerEvent, MetricSource.Points, PluginId("demo"),
    )
    private val nextAt = MetricDescriptor(
        MetricId("demo.next_at"), t, t, Units.EPOCH_MILLISECOND, ValueType.TIMESTAMP, setOf(Aggregation.LAST), Aggregation.LAST,
        Resolution.Sampled(300_000), MetricSource.Points, PluginId("demo"),
    )
    private val posture = StateDescriptor(StateId("core.activity.posture"), t, t, listOf(StateValue("SEDENTARY", t)), owner = PluginId.CORE)
    private val intakeEvent = EventDescriptor(EventType("demo.intake"), t, t, listOf(FieldSpec("ml", FieldType.INT, Units.MILLILITRE)), PluginId("demo"))

    private val catalog = object : WidgetCatalog {
        private val metrics = listOf(sitting, active, intake, nextAt).associateBy { it.id }
        override fun metric(id: MetricId) = metrics[id]
        override fun state(id: StateId) = posture.takeIf { it.id == id }
        override fun event(type: EventType) = intakeEvent.takeIf { it.type == type }
    }

    private fun spec(preset: String, bindings: String = "{}", options: String = "{}") = ModelJson.decodeFromString(
        WidgetSpec.serializer(), """{"id":"w","preset":"$preset","title":"T","bindings":$bindings,"options":$options}""",
    )

    private fun valid(spec: WidgetSpec): ParsedWidget {
        val result = WidgetPresets.validate(spec, catalog)
        assertThat(result).isInstanceOf(WidgetValidation.Valid::class.java)
        return (result as WidgetValidation.Valid).widget
    }

    private fun errors(spec: WidgetSpec, withCatalog: Boolean = true): List<String> {
        val result = WidgetPresets.validate(spec, if (withCatalog) catalog else null)
        assertThat(result).isInstanceOf(WidgetValidation.Invalid::class.java)
        return (result as WidgetValidation.Invalid).errors
    }

    private fun assertError(spec: WidgetSpec, fragment: String, withCatalog: Boolean = true) {
        val errors = errors(spec, withCatalog)
        assertWithMessage("errors $errors contain '$fragment'").that(errors.any { fragment in it }).isTrue()
    }

    @Test
    fun `status - valid with and without options`() {
        val w = valid(spec("status", """{"value":{"state":"core.activity.posture"}}"""))
        assertThat(w.binding("value")).isEqualTo(WidgetBinding.State(StateId("core.activity.posture"), null))
        assertThat(valid(spec("status", """{"value":{"state":"core.activity.posture"}}""", """{"showConfidence":false}""")).options.showConfidence).isFalse()
    }

    @Test
    fun `status - invalid`() {
        assertError(spec("status"), "Missing binding 'value'")
        assertError(spec("status", """{"value":{"metric":"demo.intake","range":"today"}}"""), "needs 'state'")
        assertError(spec("status", """{"value":{"state":"core.unknown_state"}}"""), "Unknown state core.unknown_state")
        assertError(spec("status", """{"value":{"state":"core.activity.posture"}}""", """{"showConfidence":"yes"}"""), "must be true or false")
        assertError(spec("status", """{"value":{"state":"core.activity.posture","colour":"red"}}"""), "unknown field 'colour'")
    }

    @Test
    fun `kpi - valid with display unit, comparison and direction`() {
        val w = valid(
            spec(
                "kpi", """{"value":{"metric":"demo.sitting_time","range":"today","agg":"sum"}}""",
                """{"unit":"min","compareTo":"yesterday","better":"lower"}""",
            ),
        )
        assertThat(w.metric("value")?.range).isEqualTo(TimeRange.Today)
        assertThat(w.options).isEqualTo(WidgetOptions(unit = "min", compareTo = CompareTo.YESTERDAY, better = Better.LOWER))
    }

    @Test
    fun `kpi - invalid`() {
        assertError(spec("kpi", """{"value":{"metric":"demo.nope","range":"today"}}"""), "Unknown metric demo.nope")
        assertError(spec("kpi", """{"value":{"metric":"demo.sitting_time","range":"today","agg":"avg"}}"""), "Aggregation avg is not allowed")
        assertError(spec("kpi", """{"value":{"metric":"demo.sitting_time","range":"today","bucket":"hour"}}"""), "must not have a 'bucket'")
        assertError(spec("kpi", """{"value":{"metric":"demo.sitting_time"}}"""), "needs 'range'")
        assertError(spec("kpi", """{"value":{"metric":"demo.sitting_time","range":"tomorrow"}}"""), "Invalid range 'tomorrow'")
        assertError(spec("kpi", """{"value":{"metric":"demo.sitting_time","range":"today"}}""", """{"unit":"ml"}"""), "does not fit metric unit ms")
        assertError(spec("kpi", """{"value":{"metric":"demo.sitting_time","range":"today"}}""", """{"unit":"furlong"}"""), "Option 'unit' must be one of")
        assertError(spec("kpi", """{"value":{"metric":"demo.sitting_time","range":"today"}}""", """{"compareTo":"last_year"}"""), "compareTo")
        assertError(spec("kpi", """{"value":{"metric":"demo.sitting_time","range":"today"}}""", """{"better":"more"}"""), "Option 'better'")
        assertError(spec("kpi", """{"value":{"metric":"demo.sitting_time","range":"today"}}""", """{"goal":3}"""), "Unknown option 'goal' for kpi")
        assertError(spec("kpi", """{"value":[{"metric":"demo.sitting_time","range":"today"}]}"""), "takes one value, not a list")
        assertError(spec("kpi", """{"value":{"metric":"demo.sitting_time","range":"today"},"extra":{}}"""), "Unknown binding 'extra'")
    }

    @Test
    fun `progress - valid with a goal binding or a fixed goal`() {
        val bound = valid(
            spec("progress", """{"value":{"metric":"demo.intake","range":"today","agg":"sum"},"goal":{"metric":"demo.intake","range":"yesterday"}}"""),
        )
        assertThat(bound.metric("goal")?.range).isEqualTo(TimeRange.Yesterday)
        val fixed = valid(spec("progress", """{"value":{"metric":"demo.sitting_time","range":"today"}}""", """{"goal":360,"unit":"min","better":"lower"}"""))
        assertThat(fixed.options.goal).isEqualTo(360.0)
    }

    @Test
    fun `progress - invalid`() {
        assertError(spec("progress", """{"value":{"metric":"demo.intake","range":"today"}}"""), "needs a 'goal' binding or a 'goal' option")
        assertError(spec("progress", """{"value":{"metric":"demo.intake","range":"today"}}""", """{"goal":-5}"""), "positive number")
        assertError(spec("progress", """{"value":{"metric":"demo.intake","range":"today"}}""", """{"goal":"2000"}"""), "positive number")
        assertError(
            spec("progress", """{"value":{"metric":"demo.intake","range":"today"},"goal":{"metric":"demo.sitting_time","range":"today"}}"""),
            "need the same unit",
        )
        assertError(
            spec("progress", """{"value":{"metric":"demo.intake","range":"today"},"goal":{"metric":"demo.intake","range":"today"}}""", """{"goal":2000}"""),
            "not both",
        )
    }

    @Test
    fun `line - valid with up to three series of one unit`() {
        val w = valid(
            spec(
                "line",
                """{"series":[{"metric":"demo.sitting_time","range":"today","bucket":"hour"},{"metric":"demo.active_time","range":"today","bucket":"hour"}]}""",
                """{"unit":"min"}""",
            ),
        )
        assertThat(w.metrics("series").map { it.bucket }).containsExactly(Bucket.HOUR, Bucket.HOUR)
        valid(spec("line", """{"series":{"metric":"demo.sitting_time","range":"days:7","bucket":"day"}}"""))
    }

    @Test
    fun `line - invalid`() {
        assertError(spec("line", """{"series":{"metric":"demo.sitting_time","range":"today"}}"""), "needs a 'bucket'")
        val four = (1..4).joinToString(",", "[", "]") { """{"metric":"demo.sitting_time","range":"today","bucket":"hour"}""" }
        assertError(spec("line", """{"series":$four}"""), "takes 1..3 values")
        assertError(spec("line", """{"series":[]}"""), "takes 1..3 values")
        assertError(
            spec("line", """{"series":[{"metric":"demo.sitting_time","range":"today","bucket":"hour"},{"metric":"demo.intake","range":"today","bucket":"hour"}]}"""),
            "need the same unit",
        )
        assertError(spec("line", """{"series":{"metric":"demo.sitting_time","range":"days:7","bucket":"minute"}}"""), "shows at most")
    }

    @Test
    fun `bar - valid`() {
        valid(spec("bar", """{"series":{"metric":"demo.sitting_time","range":"days:7","bucket":"day"}}""", """{"unit":"h"}"""))
        valid(spec("bar", """{"series":{"metric":"demo.intake","range":"today","bucket":"hour","agg":"sum"}}"""))
    }

    @Test
    fun `bar - invalid`() {
        assertError(spec("bar", """{"series":{"metric":"demo.sitting_time","range":"days:7","bucket":"hour"}}"""), "at most 50")
        assertError(
            spec("bar", """{"series":[{"metric":"demo.sitting_time","range":"days:7","bucket":"day"},{"metric":"demo.active_time","range":"days:7","bucket":"day"}]}"""),
            "takes one value, not a list",
        )
        assertError(spec("bar", """{"series":{"metric":"demo.sitting_time","range":"days:7","bucket":"day"}}""", """{"compareTo":"yesterday"}"""), "Unknown option 'compareTo' for bar")
        assertError(spec("bar", """{"series":{"metric":"demo.sitting_time","range":"days:7","bucket":"week"}}"""), "Binding 'series'")
    }

    @Test
    fun `timeline - valid`() {
        val w = valid(spec("timeline", """{"value":{"state":"core.activity.posture","range":"today"}}"""))
        assertThat(w.binding("value")).isEqualTo(WidgetBinding.State(StateId("core.activity.posture"), TimeRange.Today))
    }

    @Test
    fun `timeline - invalid`() {
        assertError(spec("timeline", """{"value":{"state":"core.activity.posture","range":"soon"}}"""), "Invalid range 'soon'")
        assertError(spec("timeline", """{"value":{"state":"core.activity.posture"}}""", """{"unit":"min"}"""), "Unknown option 'unit' for timeline")
        assertError(spec("timeline", """{"value":"core.activity.posture"}"""), "must be an object")
    }

    @Test
    fun `countdown - valid`() {
        valid(spec("countdown", """{"target":{"metric":"demo.next_at","range":"today","agg":"last"}}"""))
    }

    @Test
    fun `countdown - invalid`() {
        assertError(spec("countdown", """{"target":{"metric":"demo.intake","range":"today"}}"""), "needs epoch_ms")
        assertError(spec("countdown", """{"value":{"metric":"demo.next_at","range":"today"}}"""), "Missing binding 'target'")
    }

    @Test
    fun `list - valid with filter, range and limit`() {
        val w = valid(spec("list", """{"events":{"events":"demo.intake","where":{"source":"WIDGET"},"range":"days:7","limit":20}}"""))
        assertThat(w.binding("events")).isEqualTo(WidgetBinding.Events(EventFilter.of("demo.intake", "source" to "WIDGET"), TimeRange.Days(7), 20))
        val prefix = valid(spec("list", """{"events":{"events":"core.reminder.*"}}"""))
        assertThat((prefix.binding("events") as WidgetBinding.Events).limit).isEqualTo(10)
    }

    @Test
    fun `list - invalid`() {
        assertError(spec("list", """{"events":{"events":"demo.unknown"}}"""), "Unknown event type demo.unknown")
        assertError(spec("list", """{"events":{"events":"demo.intake","limit":500}}"""), "'limit' must be within 1..50")
        assertError(spec("list", """{"events":{"events":"demo.intake","where":{"ml":{"gt":3}}}}"""), "must be a plain value")
        assertError(spec("list", """{"events":{"events":"Not An Id"}}"""), "Invalid data ID")
    }

    @Test
    fun `actions - valid`() {
        val w = valid(
            spec(
                "actions", options = """{"buttons":[{"label":{"en":"+150 ml","de":"+150 ml"},"action":"intake","args":{"ml":150}},{"label":"Snooze","action":"snooze"}]}""",
            ),
        )
        assertThat(w.options.buttons.map { it.action }).containsExactly("intake", "snooze").inOrder()
        assertThat(w.options.buttons[1].label.english).isEqualTo("Snooze")
    }

    @Test
    fun `actions - invalid`() {
        assertError(spec("actions"), "actions needs 1..4 'buttons'")
        assertError(spec("actions", options = """{"buttons":[]}"""), "actions needs 1..4 'buttons'")
        assertError(spec("actions", options = """{"buttons":[{"label":"x","action":"Do It"}]}"""), "valid 'action'")
        assertError(spec("actions", options = """{"buttons":[{"label":{"de":"nur Deutsch"},"action":"go"}]}"""), "English text")
        assertError(spec("actions", options = """{"buttons":[{"label":"x","action":"go","args":[1]}]}"""), "'args' must be an object")
        assertError(spec("actions", """{"value":{"state":"core.activity.posture"}}""", """{"buttons":[{"label":"x","action":"go"}]}"""), "Unknown binding 'value'")
    }

    @Test
    fun `bar and line - moving average, average line and event markers`() {
        val w = valid(spec(
            "bar",
            """{"series":{"metric":"demo.intake","range":"today","bucket":"half_hour"},"markers":{"events":"demo.intake"}}""",
            """{"movingAverage":4,"averageLine":true}""",
        ))
        assertThat(w.options.movingAverage).isEqualTo(4)
        assertThat(w.options.averageLine).isTrue()
        assertThat((w.binding("markers") as WidgetBinding.Events).filter).isEqualTo(EventFilter("demo.intake"))
        valid(spec("line", """{"series":{"metric":"demo.intake","range":"days:7","bucket":"day"},"markers":{"events":"demo.intake","range":"days:7"}}"""))
        assertError(spec("bar", """{"series":{"metric":"demo.intake","range":"today","bucket":"hour"}}""", """{"movingAverage":1}"""), "within 2..12")
        assertError(spec("bar", """{"series":{"metric":"demo.intake","range":"today","bucket":"hour"}}""", """{"averageLine":"yes"}"""), "true or false")
        assertError(spec("bar", """{"series":{"metric":"demo.intake","range":"today","bucket":"hour"},"markers":{"events":"demo.nope"}}"""), "Unknown event type demo.nope")
    }

    @Test
    fun `list - edit and delete actions`() {
        val w = valid(spec("list", """{"events":{"events":"demo.intake"}}""", """{"editAction":"edit_intake","editField":"ml","deleteAction":"delete_intake"}"""))
        assertThat(w.options.editAction).isEqualTo("edit_intake")
        assertThat(w.options.editField).isEqualTo("ml")
        assertThat(w.options.deleteAction).isEqualTo("delete_intake")
        assertError(spec("list", """{"events":{"events":"demo.intake"}}""", """{"editAction":"edit_intake"}"""), "needs an 'editField'")
        assertError(spec("list", """{"events":{"events":"demo.intake"}}""", """{"editField":"ml"}"""), "needs an 'editAction'")
        assertError(spec("list", """{"events":{"events":"demo.intake"}}""", """{"deleteAction":"Delete!"}"""), "must be an action name")
    }

    @Test
    fun `actions - a button may ask for a number first`() {
        val w = valid(spec("actions", options = """{"buttons":[{"label":"Other","action":"intake","input":{"arg":"ml","unit":"ml","min":1,"max":2000,"default":300}}]}"""))
        assertThat(w.options.buttons.single().input).isEqualTo(ButtonInput("ml", "ml", 1.0, 2000.0, 300.0))
        assertError(spec("actions", options = """{"buttons":[{"label":"x","action":"go","input":{"arg":"ml","min":5,"max":5}}]}"""), "'min' < 'max'")
        assertError(spec("actions", options = """{"buttons":[{"label":"x","action":"go","input":{"min":1,"max":5}}]}"""), "needs an 'arg'")
        assertError(spec("actions", options = """{"buttons":[{"label":"x","action":"go","input":{"arg":"ml","min":1,"max":5,"default":9}}]}"""), "within min..max")
        assertError(spec("actions", options = """{"buttons":[{"label":"x","action":"go","input":{"arg":"ml","min":1,"max":5,"unit":"furlong"}}]}"""), "'input.unit'")
    }

    @Test
    fun `day_summary - items in different units, today only, day option`() {
        val w = valid(spec(
            "day_summary",
            """{"items":[{"metric":"demo.intake","range":"today","label":"Water","unit":"l"},{"metric":"demo.sitting_time","range":"today","unit":"h"}]}""",
            """{"day":-2}""",
        ))
        assertThat(w.options.day).isEqualTo(-2)
        val items = w.bindings.getValue("items").map { it as WidgetBinding.Metric }
        assertThat(items.map { it.unit }).containsExactly("l", "h").inOrder()
        assertThat(items.first().label).isEqualTo(LocalizedText.verbatim("Water"))
        assertThat(valid(spec("day_summary", """{"items":[{"metric":"demo.intake","range":"today"}]}""")).options.day).isEqualTo(-1)
        assertError(spec("day_summary", """{"items":[{"metric":"demo.intake","range":"days:7"}]}"""), "needs the range 'today'")
        assertError(spec("day_summary", """{"items":[{"metric":"demo.intake","range":"today","offset":"-1d"}]}"""), "must not have an 'offset'")
        assertError(spec("day_summary", """{"items":[{"metric":"demo.intake","range":"today","unit":"min"}]}"""), "does not fit metric unit")
        assertError(spec("day_summary", """{"items":[{"metric":"demo.intake","range":"today"}]}""", """{"day":1}"""), "within -60..0")
    }

    @Test
    fun `table - one row per day, columns in different units`() {
        val w = valid(spec(
            "table",
            """{"columns":[{"metric":"demo.intake","range":"days:7","bucket":"day","label":"Water"},{"metric":"demo.sitting_time","range":"days:7","bucket":"day","unit":"h"}]}""",
            """{"averageLine":true}""",
        ))
        assertThat(w.metrics("columns")).hasSize(2)
        assertError(spec("table", """{"columns":[{"metric":"demo.intake","range":"days:7","bucket":"hour"}]}"""), "needs the bucket 'day'")
        assertError(spec("table", """{"columns":[{"metric":"demo.intake","range":"days:30","bucket":"day"}]}"""), "table shows at most 15")
    }

    @Test
    fun `unknown preset and structure-only validation`() {
        assertError(spec("gauge"), "Unknown preset 'gauge'")
        assertThat(WidgetPresets.validate(spec("kpi", """{"value":{"metric":"demo.nope","range":"today"}}"""))).isInstanceOf(WidgetValidation.Valid::class.java)
        assertError(spec("kpi", """{"value":{"metric":"demo.nope","range":"today","bucket":"day"}}"""), "must not have a 'bucket'", withCatalog = false)
    }

    @Test
    fun `display units convert both ways`() {
        assertThat(DisplayUnits.toDisplay(5_400_000.0, Units.MILLISECOND, "h")).isEqualTo(1.5)
        assertThat(DisplayUnits.toCanonical(45.0, Units.MILLISECOND, "min")).isEqualTo(2_700_000.0)
        assertThat(DisplayUnits.toDisplay(0.25, Units.RATIO, "%")).isEqualTo(25.0)
        assertThat(DisplayUnits.toDisplay(1_500.0, Units.MILLILITRE, null)).isEqualTo(1_500.0)
        assertThat(DisplayUnits.compatible(Units.MILLISECOND, "min")).isTrue()
        assertThat(DisplayUnits.compatible(Units.EPOCH_MILLISECOND, "min")).isFalse()
    }
}
