package com.yusuaois.stillalive.core.model

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.Bucket
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.Resolution
import com.yusuaois.stillalive.core.model.data.TimeMask
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.data.ValueType
import com.yusuaois.stillalive.core.model.id.DataIds
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.json.ModelJson
import com.yusuaois.stillalive.core.model.query.DurationText
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import kotlinx.serialization.encodeToString
import org.junit.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class ContractJsonTest {

    @Test
    fun `the query example of the data contract parses`() {
        val q = ModelJson.decodeFromString<MetricQuery>("""{"metric":"sedentary.sitting_time","range":"today","bucket":"hour","agg":"sum"}""")
        assertThat(q).isEqualTo(MetricQuery(MetricId("sedentary.sitting_time"), TimeRange.Today, bucket = Bucket.HOUR, agg = Aggregation.SUM))
        assertThat(ModelJson.encodeToString(q)).isEqualTo("""{"metric":"sedentary.sitting_time","range":"today","bucket":"hour","agg":"sum"}""")
    }

    @Test
    fun `range grammar and offset round-trip`() {
        val json = """{"metric":"hydration.intake","range":"last:24h","offset":"-1d"}"""
        val q = ModelJson.decodeFromString<MetricQuery>(json)
        assertThat(q.range).isEqualTo(TimeRange.Last(24.hours))
        assertThat(q.offset).isEqualTo(-(1.days))
        assertThat(ModelJson.encodeToString(q)).isEqualTo("""{"metric":"hydration.intake","range":"last:1d","offset":"-1d"}""")
        assertThat(ModelJson.decodeFromString<MetricQuery>(ModelJson.encodeToString(q))).isEqualTo(q)

        assertThat(TimeRange.parse("days:7")).isEqualTo(TimeRange.Days(7))
        assertThat(TimeRange.parse("this_week")).isEqualTo(TimeRange.ThisWeek)
        val absolute = ModelJson.decodeFromString<MetricQuery>("""{"metric":"core.activity.steps","range":{"from":1,"to":5}}""")
        assertThat(absolute.range).isEqualTo(TimeRange.Absolute(1, 5))
        assertFailsWith<IllegalArgumentException> { TimeRange.parse("fortnight") }
        assertFailsWith<IllegalArgumentException> { MetricQuery(MetricId("a.b"), TimeRange.Today, offset = 1.days) }
    }

    @Test
    fun `durations use the compact syntax`() {
        assertThat(DurationText.parse("10m")).isEqualTo(10.minutes)
        assertThat(DurationText.parse("-1d")).isEqualTo(-(1.days))
        assertThat(DurationText.format(90.minutes)).isEqualTo("90m")
        assertThat(DurationText.format(48.hours)).isEqualTo("2d")
        assertFailsWith<IllegalArgumentException> { DurationText.parse("10 minutes") }
    }

    @Test
    fun `IDs follow the grammar and namespaces`() {
        assertThat(DataIds.isValid("sedentary.sitting_time")).isTrue()
        assertThat(DataIds.isValid("Sedentary.x")).isFalse()
        assertThat(DataIds.isValid("nodot")).isFalse()
        assertThat(DataIds.namespaceOf("user.focus_breaks.score")).isEqualTo("user.focus_breaks")
        assertThat(DataIds.namespaceOf("core.activity.posture")).isEqualTo("core")
        assertFailsWith<IllegalArgumentException> { MetricId("bad id") }
        assertThat(PluginId("user.focus_breaks").value).isEqualTo("user.focus_breaks")
    }

    @Test
    fun `localized text resolves and accepts a plain string`() {
        val text = ModelJson.decodeFromString<LocalizedText>("""{"en":"Sitting today","de":"Sitzzeit heute"}""")
        assertThat(text.resolve("de-DE")).isEqualTo("Sitzzeit heute")
        assertThat(text.resolve("fr")).isEqualTo("Sitting today")
        assertThat(ModelJson.decodeFromString<LocalizedText>("\"Focus score\"").english).isEqualTo("Focus score")
        assertFailsWith<IllegalArgumentException> { LocalizedText(mapOf("de" to "nur Deutsch")) }
    }

    @Test
    fun `event filters match type patterns and payload fields`() {
        val f = EventFilter.of("core.reminder.fired", "pluginId" to "sedentary")
        assertThat(f.matchesType("core.reminder.fired")).isTrue()
        assertThat(EventFilter("sedentary.*").matchesType("sedentary.break")).isTrue()
        assertThat(EventFilter("sedentary.*").matchesType("hydration.intake")).isFalse()
    }

    @Test
    fun `metric descriptors reject meaningless aggregations and units`() {
        val ok = sittingTime()
        assertThat(ok.defaultAggregation).isEqualTo(Aggregation.SUM)
        assertFailsWith<IllegalArgumentException> { sittingTime(aggregations = setOf(Aggregation.SUM, Aggregation.AVG)) }
        assertFailsWith<IllegalArgumentException> { sittingTime(unit = "minutes") }
    }

    @Test
    fun `declarative metric sources are JSON`() {
        val json = ModelJson.encodeToString<MetricSource>(MetricSource.TimeInState(StateId("core.activity.posture"), setOf("SEDENTARY"), TimeMask.AWAKE))
        assertThat(json).isEqualTo("""{"type":"time_in_state","state":"core.activity.posture","values":["SEDENTARY"],"mask":"AWAKE"}""")
        assertThat(ModelJson.decodeFromString<MetricSource>(json)).isInstanceOf(MetricSource.TimeInState::class.java)
        val descriptor = sittingTime()
        assertThat(ModelJson.decodeFromString<MetricDescriptor>(ModelJson.encodeToString(descriptor))).isEqualTo(descriptor)
    }

    private fun sittingTime(aggregations: Set<Aggregation> = setOf(Aggregation.SUM), unit: String = Units.MILLISECOND) = MetricDescriptor(
        id = MetricId("sedentary.sitting_time"),
        displayName = LocalizedText.of("Sitting time", "Sitzzeit", "坐着的时间"),
        description = LocalizedText.verbatim("Sedentary time while awake"),
        unit = unit,
        valueType = ValueType.DURATION,
        aggregations = aggregations,
        defaultAggregation = Aggregation.SUM,
        resolution = Resolution.Exact,
        source = MetricSource.TimeInState(StateId("core.activity.posture"), setOf("SEDENTARY"), TimeMask.AWAKE),
        owner = PluginId("sedentary"),
    )
}
