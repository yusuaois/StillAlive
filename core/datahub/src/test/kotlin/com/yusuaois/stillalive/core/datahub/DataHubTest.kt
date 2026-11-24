package com.yusuaois.stillalive.core.datahub

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.common.time.VirtualClock
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.datahub.store.InMemoryStores
import com.yusuaois.stillalive.core.model.data.Aggregation
import com.yusuaois.stillalive.core.model.data.DailyWindow
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.MetricDescriptor
import com.yusuaois.stillalive.core.model.data.MetricSource
import com.yusuaois.stillalive.core.model.data.Resolution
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
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test
import java.time.ZoneId
import kotlin.test.assertFailsWith
import kotlin.time.Duration

class DataHubTest {

    private object NoWait : WallTimeSource {
        override fun elapsedNanos() = 0L
        override suspend fun sleep(duration: Duration) = yield()
    }

    private val hydration = PluginId("hydration")
    private val intake = MetricDescriptor(
        MetricId("hydration.intake"), LocalizedText.verbatim("Intake"), LocalizedText.verbatim("Volume drunk"), Units.MILLILITRE,
        ValueType.COUNTER, setOf(Aggregation.SUM), Aggregation.SUM, Resolution.PerEvent,
        MetricSource.EventField(EventFilter("hydration.intake"), "ml"), hydration,
    )

    private fun hub(): Pair<VirtualClock, DataHub> {
        val clock = VirtualClock(1_795_248_000_000, ZoneId.of("Europe/Berlin"))
        val catalog = DataCatalog().apply { register(hydration, metrics = listOf(intake)) }
        return clock to DataHub(clock, catalog, InMemoryStores(), { DailyWindow.parse("07:00", "23:00") }, NoWait)
    }

    private fun drink(at: Long, ml: Int) =
        Event(type = EventType("hydration.intake"), at = at, source = hydration, payload = JsonObject(mapOf("ml" to JsonPrimitive(ml))))

    @Test
    fun `observe emits the current value and every relevant change`() = runTest {
        val (clock, hub) = hub()
        hub.observe(MetricQuery(MetricId("hydration.intake"), TimeRange.Today)).test {
            assertThat(awaitItem().value).isEqualTo(0.0)
            hub.appendEvent(drink(clock.now() - 1, 250))
            assertThat(awaitItem().value).isEqualTo(250.0)
            hub.appendEvent(drink(clock.now() - 1, 150))
            assertThat(awaitItem().value).isEqualTo(400.0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `state flows follow segment transitions`() = runTest {
        val (clock, hub) = hub()
        val posture = StateId("core.activity.posture")
        hub.setState(posture, "SEDENTARY", clock.now())
        assertThat(hub.state(posture).value.value).isEqualTo("SEDENTARY")
        hub.setState(posture, "ACTIVE", clock.now() + 60_000)
        assertThat(hub.state(posture).value.since).isEqualTo(clock.now() + 60_000)
        clock.advanceBy(kotlin.time.Duration.parse("2m"))
        assertThat(hub.segments(posture, TimeRange.Today).map { it.value }).containsExactly("SEDENTARY", "ACTIVE").inOrder()
    }

    @Test
    fun `event flow delivers matching events only`() = runTest {
        val (clock, hub) = hub()
        hub.eventFlow(EventFilter("hydration.*")).test {
            hub.appendEvent(Event(type = EventType("sedentary.break"), at = clock.now(), source = PluginId("sedentary")))
            hub.appendEvent(drink(clock.now(), 250))
            assertThat(awaitItem().type.value).isEqualTo("hydration.intake")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `the catalog enforces namespaces and single ownership`() {
        val catalog = DataCatalog()
        assertFailsWith<IllegalArgumentException> { catalog.register(PluginId("sedentary"), metrics = listOf(intake)) }
        catalog.register(hydration, metrics = listOf(intake))
        assertThat(catalog.metric(MetricId("hydration.intake"))).isEqualTo(intake)
        catalog.unregister(hydration)
        assertThat(catalog.metrics).isEmpty()
    }
}
