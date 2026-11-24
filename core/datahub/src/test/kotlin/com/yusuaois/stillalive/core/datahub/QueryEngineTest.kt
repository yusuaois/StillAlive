package com.yusuaois.stillalive.core.datahub

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.common.time.VirtualClock
import com.yusuaois.stillalive.core.datahub.query.InvalidQueryException
import com.yusuaois.stillalive.core.datahub.query.QueryEngine
import com.yusuaois.stillalive.core.datahub.store.InMemoryStores
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.Bucket
import com.yusuaois.stillalive.core.model.data.DailyWindow
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.Resolution
import com.yusuaois.stillalive.core.model.data.TimeMask
import com.yusuaois.stillalive.core.model.data.Units
import com.yusuaois.stillalive.core.model.data.ValueType
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.MetricQuery
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class QueryEngineTest {

    private val berlin = ZoneId.of("Europe/Berlin")
    private fun t(text: String) = LocalDateTime.parse(text).atZone(berlin).toInstant().toEpochMilli()
    private val minute = 60_000.0

    private val posture = StateId("core.activity.posture")
    private val bout = StateId("sedentary.bout")
    private val sedentary = PluginId("sedentary")
    private val hydration = PluginId("hydration")

    private fun metric(id: String, owner: PluginId, source: MetricSource, aggs: Set<Aggregation>, default: Aggregation, unit: String = Units.MILLISECOND, type: ValueType = ValueType.DURATION) =
        MetricDescriptor(MetricId(id), LocalizedText.verbatim(id), LocalizedText.verbatim(id), unit, type, aggs, default, Resolution.Exact, source, owner)

    private val catalog = DataCatalog().apply {
        register(sedentary, metrics = listOf(
            metric("sedentary.sitting_time", sedentary, MetricSource.TimeInState(posture, setOf("SEDENTARY"), TimeMask.AWAKE), setOf(Aggregation.SUM), Aggregation.SUM),
            metric("sedentary.ratio", sedentary, MetricSource.TimeShare(posture, setOf("SEDENTARY"), setOf("SEDENTARY", "STANDING", "ACTIVE"), TimeMask.AWAKE), setOf(Aggregation.AVG), Aggregation.AVG, Units.RATIO, ValueType.RATIO),
            metric("sedentary.longest_bout", sedentary, MetricSource.SegmentDurations(bout, setOf("BOUT")), setOf(Aggregation.MAX, Aggregation.COUNT, Aggregation.SUM), Aggregation.MAX),
            metric("sedentary.long_bouts_count", sedentary, MetricSource.SegmentDurations(bout, setOf("BOUT"), 30 * 60_000), setOf(Aggregation.COUNT), Aggregation.COUNT, Units.COUNT, ValueType.COUNTER),
            metric("sedentary.current_bout_duration", sedentary, MetricSource.OpenSegmentAge(bout, setOf("BOUT")), setOf(Aggregation.LAST), Aggregation.LAST),
            metric("sedentary.breaks_count", sedentary, MetricSource.EventCount(EventFilter("sedentary.break")), setOf(Aggregation.SUM), Aggregation.SUM, Units.COUNT, ValueType.COUNTER),
            metric("sedentary.compliance_rate", sedentary, MetricSource.EventRatio(EventFilter("sedentary.reminder_complied"), EventFilter.of("core.reminder.fired", "pluginId" to "sedentary")), setOf(Aggregation.AVG), Aggregation.AVG, Units.RATIO, ValueType.RATIO),
        ))
        register(hydration, metrics = listOf(
            metric("hydration.intake", hydration, MetricSource.EventField(EventFilter("hydration.intake"), "ml"), setOf(Aggregation.SUM, Aggregation.COUNT, Aggregation.AVG), Aggregation.SUM, Units.MILLILITRE, ValueType.COUNTER),
            metric("hydration.goal", hydration, MetricSource.Points, setOf(Aggregation.LAST), Aggregation.LAST, Units.MILLILITRE, ValueType.GAUGE),
        ))
    }

    private suspend fun fixture(now: String): Pair<VirtualClock, QueryEngine> {
        val clock = VirtualClock(t(now), berlin)
        val stores = InMemoryStores()
        val s = stores.segments
        s.transition(posture, "SEDENTARY", t("2026-11-21T06:00:00")); s.transition(posture, null, t("2026-11-21T06:30:00"))
        s.transition(posture, "ACTIVE", t("2026-11-21T08:30:00"))
        s.transition(posture, "SEDENTARY", t("2026-11-21T08:47:00"))
        s.transition(posture, "ACTIVE", t("2026-11-21T09:50:00"))
        s.transition(posture, "STANDING", t("2026-11-21T09:55:00"))
        s.transition(posture, "SEDENTARY", t("2026-11-21T10:00:00"))
        s.transition(bout, "BOUT", t("2026-11-21T08:47:00")); s.transition(bout, null, t("2026-11-21T09:50:00"))
        s.transition(bout, "BOUT", t("2026-11-21T10:00:00"))
        val e = stores.events
        e.append(Event(type = EventType("sedentary.break"), at = t("2026-11-21T09:50:00"), source = sedentary))
        e.append(Event(type = EventType("core.reminder.fired"), at = t("2026-11-21T09:32:00"), source = PluginId.CORE, payload = JsonObject(mapOf("pluginId" to JsonPrimitive("sedentary")))))
        e.append(Event(type = EventType("core.reminder.fired"), at = t("2026-11-21T09:47:00"), source = PluginId.CORE, payload = JsonObject(mapOf("pluginId" to JsonPrimitive("sedentary")))))
        e.append(Event(type = EventType("sedentary.reminder_complied"), at = t("2026-11-21T09:50:00"), source = sedentary))
        e.append(Event(type = EventType("hydration.intake"), at = t("2026-11-21T09:00:00"), source = hydration, payload = JsonObject(mapOf("ml" to JsonPrimitive(250)))))
        e.append(Event(type = EventType("hydration.intake"), at = t("2026-11-21T10:10:00"), source = hydration, payload = JsonObject(mapOf("ml" to JsonPrimitive(150)))))
        stores.points.add(MetricPoint(MetricId("hydration.goal"), t("2026-11-21T09:00:00"), 2050.0))
        stores.points.add(MetricPoint(MetricId("hydration.goal"), t("2026-11-21T10:00:00"), 2110.0))
        val awake = DailyWindow.parse("07:00", "23:00")
        return clock to QueryEngine(clock, catalog, stores, { awake }) { null }
    }

    private fun q(id: String, range: TimeRange = TimeRange.Today, bucket: Bucket? = null, agg: Aggregation? = null) =
        MetricQuery(MetricId(id), range, bucket = bucket, agg = agg)

    @Test
    fun `sitting time clips segments, open segments end now, the awake mask applies`() = runTest {
        val (_, engine) = fixture("2026-11-21T10:20:00")
        val total = engine.evaluate(q("sedentary.sitting_time")).value!!
        assertThat(total / minute).isEqualTo(63.0 + 20.0)
        val hourly = engine.evaluate(q("sedentary.sitting_time", bucket = Bucket.HOUR))
        assertThat(hourly.buckets).hasSize(11)
        val byHour = hourly.buckets.associate { java.time.Instant.ofEpochMilli(it.start).atZone(berlin).hour to it.value!! / minute }
        assertThat(byHour[6]).isEqualTo(0.0)
        assertThat(byHour[8]).isEqualTo(13.0)
        assertThat(byHour[9]).isEqualTo(50.0)
        assertThat(byHour[10]).isEqualTo(20.0)
        assertThat(hourly.summary!!.sum!! / minute).isEqualTo(83.0)
    }

    @Test
    fun `ratio, segment durations, open segment age`() = runTest {
        val (_, engine) = fixture("2026-11-21T10:20:00")
        assertThat(engine.evaluate(q("sedentary.ratio")).value).isWithin(1e-9).of(83.0 / 110.0)
        assertThat(engine.evaluate(q("sedentary.longest_bout")).value!! / minute).isEqualTo(63.0)
        assertThat(engine.evaluate(q("sedentary.longest_bout", agg = Aggregation.COUNT)).value).isEqualTo(2.0)
        assertThat(engine.evaluate(q("sedentary.long_bouts_count")).value).isEqualTo(1.0)
        assertThat(engine.evaluate(q("sedentary.current_bout_duration")).value!! / minute).isEqualTo(20.0)
        assertThat(engine.evaluate(q("sedentary.current_bout_duration", range = TimeRange.Yesterday)).value).isEqualTo(0.0)
    }

    @Test
    fun `event counts, fields and ratios`() = runTest {
        val (_, engine) = fixture("2026-11-21T10:20:00")
        assertThat(engine.evaluate(q("sedentary.breaks_count")).value).isEqualTo(1.0)
        assertThat(engine.evaluate(q("sedentary.compliance_rate")).value).isEqualTo(0.5)
        assertThat(engine.evaluate(q("hydration.intake")).value).isEqualTo(400.0)
        assertThat(engine.evaluate(q("hydration.intake", agg = Aggregation.COUNT)).value).isEqualTo(2.0)
        assertThat(engine.evaluate(q("hydration.intake", agg = Aggregation.AVG)).value).isEqualTo(200.0)
        assertThat(engine.evaluate(q("hydration.goal")).value).isEqualTo(2110.0)
        val hourlyGoal = engine.evaluate(q("hydration.goal", bucket = Bucket.HOUR)).buckets
        assertThat(hourlyGoal.first().value).isNull()
    }

    @Test
    fun `every aggregation of the data contract behaves as specified`() = runTest {
        val clock = VirtualClock(t("2026-11-21T12:00:00"), berlin)
        val stores = InMemoryStores()
        val owner = PluginId("user.agg")
        val all = Aggregation.entries.toSet()
        val cat = DataCatalog().apply {
            register(owner, metrics = listOf(
                metric("user.agg.points", owner, MetricSource.Points, all, Aggregation.LAST, Units.COUNT, ValueType.GAUGE),
                metric("user.agg.bouts", owner, MetricSource.SegmentDurations(bout.let { StateId("user.agg.bout") }, setOf("ON")),
                    setOf(Aggregation.SUM, Aggregation.AVG, Aggregation.MIN, Aggregation.MAX, Aggregation.COUNT), Aggregation.MAX),
                metric("user.agg.count", owner, MetricSource.EventCount(EventFilter("user.agg.tick")), setOf(Aggregation.SUM, Aggregation.COUNT), Aggregation.SUM, Units.COUNT, ValueType.COUNTER),
                metric("user.agg.field", owner, MetricSource.EventField(EventFilter("user.agg.tick"), "v"), all, Aggregation.SUM, Units.COUNT, ValueType.COUNTER),
            ))
        }
        listOf(3.0 to "09:00", 7.0 to "10:00", 5.0 to "11:00").forEach { (v, time) ->
            stores.points.add(MetricPoint(MetricId("user.agg.points"), t("2026-11-21T$time:00"), v))
            stores.events.append(Event(type = EventType("user.agg.tick"), at = t("2026-11-21T$time:00"), source = owner,
                payload = JsonObject(mapOf("v" to JsonPrimitive(v)))))
        }
        val b = StateId("user.agg.bout")
        stores.segments.transition(b, "ON", t("2026-11-21T08:00:00")); stores.segments.transition(b, null, t("2026-11-21T08:10:00"))
        stores.segments.transition(b, "ON", t("2026-11-21T09:00:00")); stores.segments.transition(b, null, t("2026-11-21T09:30:00"))
        val engine = QueryEngine(clock, cat, stores, { DailyWindow.parse("07:00", "23:00") }) { null }
        suspend fun v(id: String, agg: Aggregation) = engine.evaluate(q(id, agg = agg)).value

        val expectedPoints = mapOf(Aggregation.SUM to 15.0, Aggregation.AVG to 5.0, Aggregation.MIN to 3.0, Aggregation.MAX to 7.0, Aggregation.LAST to 5.0, Aggregation.COUNT to 3.0)
        expectedPoints.forEach { (agg, expected) -> assertThat(v("user.agg.points", agg)).isEqualTo(expected) }
        expectedPoints.forEach { (agg, expected) -> assertThat(v("user.agg.field", agg)).isEqualTo(expected) }
        assertThat(v("user.agg.bouts", Aggregation.SUM)!! / minute).isEqualTo(40.0)
        assertThat(v("user.agg.bouts", Aggregation.AVG)!! / minute).isEqualTo(20.0)
        assertThat(v("user.agg.bouts", Aggregation.MIN)!! / minute).isEqualTo(10.0)
        assertThat(v("user.agg.bouts", Aggregation.MAX)!! / minute).isEqualTo(30.0)
        assertThat(v("user.agg.bouts", Aggregation.COUNT)).isEqualTo(2.0)
        assertThat(v("user.agg.count", Aggregation.SUM)).isEqualTo(3.0)
        assertThat(v("user.agg.count", Aggregation.COUNT)).isEqualTo(3.0)
        val yesterday = engine.evaluate(q("user.agg.points", range = TimeRange.Yesterday, agg = Aggregation.SUM)).value
        assertThat(yesterday).isEqualTo(0.0)
        assertThat(engine.evaluate(q("user.agg.points", range = TimeRange.Yesterday, agg = Aggregation.AVG)).value).isNull()
    }

    @Test
    fun `invalid queries are rejected`() = runTest {
        val (_, engine) = fixture("2026-11-21T10:20:00")
        assertFailsWith<InvalidQueryException> { engine.evaluate(q("sedentary.sitting_time", agg = Aggregation.AVG)) }
        assertFailsWith<InvalidQueryException> { engine.evaluate(q("sedentary.current_bout_duration", bucket = Bucket.HOUR)) }
        assertFailsWith<InvalidQueryException> { engine.evaluate(q("sedentary.unknown")) }
    }

    @Test
    fun `relative ranges resolve in local time`() {
        val now = t("2026-11-21T10:20:00")
        assertThat(QueryEngine.resolve(TimeRange.Today, null, now, berlin)).isEqualTo(t("2026-11-21T00:00:00") to now + 1)
        assertThat(QueryEngine.resolve(TimeRange.Yesterday, null, now, berlin)).isEqualTo(t("2026-11-20T00:00:00") to t("2026-11-21T00:00:00"))
        assertThat(QueryEngine.resolve(TimeRange.ThisWeek, null, now, berlin).first).isEqualTo(t("2026-11-16T00:00:00"))
        assertThat(QueryEngine.resolve(TimeRange.Days(7), null, now, berlin).first).isEqualTo(t("2026-11-15T00:00:00"))
        assertThat(QueryEngine.resolve(TimeRange.Last(24.hours), null, now, berlin).first).isEqualTo(t("2026-11-20T10:20:00"))
        assertThat(QueryEngine.resolve(TimeRange.Today, -(1.days), now, berlin)).isEqualTo(t("2026-11-20T00:00:00") to t("2026-11-20T10:20:00") + 1)
    }

    @Test
    fun `day and hour buckets follow local time on the DST change`() = runTest {
        // 2026-10-25 in Berlin has 25 hours.
        val dayBuckets = QueryEngine.buckets(t("2026-10-24T12:00:00"), t("2026-10-26T12:00:00"), Bucket.DAY, berlin)
        assertThat(dayBuckets.map { (it.second - it.first) / 3_600_000 }).containsExactly(24L, 25L, 24L).inOrder()
        val hours = QueryEngine.buckets(t("2026-10-25T00:00:00"), t("2026-10-26T00:00:00"), Bucket.HOUR, berlin)
        assertThat(hours).hasSize(25)
        val clock = VirtualClock(t("2026-10-26T12:00:00"), berlin)
        val stores = InMemoryStores()
        stores.segments.transition(posture, "SEDENTARY", t("2026-10-25T00:00:00"))
        stores.segments.transition(posture, null, t("2026-10-26T00:00:00"))
        val cat = DataCatalog().apply {
            register(sedentary, metrics = listOf(metric("sedentary.sitting_time", sedentary, MetricSource.TimeInState(posture, setOf("SEDENTARY")), setOf(Aggregation.SUM), Aggregation.SUM)))
        }
        val engine = QueryEngine(clock, cat, stores, { DailyWindow.parse("07:00", "23:00") }) { null }
        val series = engine.evaluate(q("sedentary.sitting_time", range = TimeRange.Days(3), bucket = Bucket.DAY))
        assertThat(series.buckets.map { it.value!! / 3_600_000 }).containsExactly(0.0, 25.0, 0.0).inOrder()
    }
}
