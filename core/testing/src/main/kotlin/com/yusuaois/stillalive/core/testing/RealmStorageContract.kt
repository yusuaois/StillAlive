package com.yusuaois.stillalive.core.testing

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.datahub.store.DataChange
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.data.StateSegment
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.notify.PersistedReminder
import com.yusuaois.stillalive.core.pluginapi.ReminderAction
import com.yusuaois.stillalive.core.pluginapi.ReminderContent
import com.yusuaois.stillalive.core.pluginapi.ReminderRequest
import com.yusuaois.stillalive.core.pluginapi.Trigger
import com.yusuaois.stillalive.core.runtime.RealmStorage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.time.Duration.Companion.minutes

/**
 * One contract for every implementation of the realm storage ports: the in-memory stores used by JVM tests and the
 * Room stores of the app must behave identically.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class RealmStorageContract {
    protected abstract fun create(): RealmStorage

    private lateinit var storage: RealmStorage

    @Before
    fun setUpStorage() {
        storage = create()
    }

    @After
    fun tearDownStorage() = runTest { storage.close() }

    private val sitting = StateId("core.activity.posture")
    private val bout = StateId("sedentary.bout")
    private val metric = MetricId("hydration.goal")
    private fun event(type: String, at: Long, payload: JsonObject = JsonObject(emptyMap())) =
        Event(type = EventType(type), at = at, source = PluginId("test_owner"), payload = payload)

    @Test
    fun `events get ascending ids and are queried half-open, by type, prefix and payload`() = runTest {
        val e = storage.stores.events
        val a = e.append(event("core.reminder.fired", 1_000, buildJsonObject { put("pluginId", "sedentary") }))
        val b = e.append(event("core.reminder.shown", 2_000))
        val c = e.append(event("core.reminder.fired", 3_000, buildJsonObject { put("pluginId", "hydration") }))
        e.append(event("hydration.intake", 3_000, buildJsonObject { put("ml", 250) }))
        assertThat(listOf(a.id, b.id, c.id)).isInOrder()
        assertThat(a.id).isGreaterThan(0L)

        assertThat(e.query(null, 1_000, 3_000).map { it.at }).containsExactly(1_000L, 2_000L).inOrder()
        assertThat(e.query(EventFilter("core.reminder.fired"), 0, 10_000).map { it.id }).containsExactly(a.id, c.id).inOrder()
        assertThat(e.query(EventFilter("core.reminder.*"), 0, 10_000)).hasSize(3)
        assertThat(e.query(EventFilter("core.reminder.fired", mapOf("pluginId" to JsonPrimitive("hydration"))), 0, 10_000).single().id).isEqualTo(c.id)
        val intake = e.query(EventFilter("hydration.intake"), 0, 10_000).single()
        assertThat(intake.payload).isEqualTo(buildJsonObject { put("ml", 250) })
        assertThat(intake.source).isEqualTo(PluginId("test_owner"))
    }

    @Test
    fun `an event can be corrected and removed, with a change on the feed`() = runTest {
        val e = storage.stores.events
        val changes = mutableListOf<DataChange>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { storage.stores.changes.collect { changes += it } }
        val a = e.append(event("hydration.intake", 1_000, buildJsonObject { put("ml", 250) }))
        val b = e.append(event("hydration.intake", 2_000, buildJsonObject { put("ml", 150) }))
        val fixed = e.update(a.id, 3_000, buildJsonObject { put("ml", 500) })!!
        assertThat(fixed.id).isEqualTo(a.id)
        assertThat(e.get(a.id)!!.payload).isEqualTo(buildJsonObject { put("ml", 500) })
        assertThat(e.query(EventFilter("hydration.intake"), 0, 10_000).map { it.id }).containsExactly(b.id, a.id).inOrder()
        assertThat(e.delete(b.id)!!.id).isEqualTo(b.id)
        assertThat(e.query(EventFilter("hydration.intake"), 0, 10_000).map { it.id }).containsExactly(a.id)
        assertThat(e.delete(b.id)).isNull()
        assertThat(e.update(9_999, 1, buildJsonObject { })).isNull()
        assertThat(e.get(9_999)).isNull()
        assertThat(changes.filterIsInstance<DataChange.EventChanged>().map { it.type }).containsExactly("hydration.intake", "hydration.intake")
        collector.cancel()
    }

    @Test
    fun `newest first with a limit, equal timestamps keep insertion order, out-of-order appends are sorted`() = runTest {
        val e = storage.stores.events
        e.append(event("test_owner.x", 5_000))
        val first = e.append(event("test_owner.x", 7_000))
        val second = e.append(event("test_owner.x", 7_000))
        e.append(event("test_owner.x", 6_000))
        assertThat(e.query(null, 0, 10_000).map { it.at }).containsExactly(5_000L, 6_000L, 7_000L, 7_000L).inOrder()
        assertThat(e.query(null, 0, 10_000, limit = 2, newestFirst = true).map { it.id }).containsExactly(second.id, first.id).inOrder()
        assertThat(e.query(null, 0, 10_000, limit = 1).single().at).isEqualTo(5_000L)
        e.deleteBetween(6_000, 7_000)
        assertThat(e.query(null, 0, 10_000).map { it.at }).containsExactly(5_000L, 7_000L, 7_000L).inOrder()
    }

    @Test
    fun `segment transitions open, close, ignore repeats and clamp to the open start`() = runTest {
        val s = storage.stores.segments
        assertThat(s.transition(sitting, "SEDENTARY", 1_000, 0.9f)).isEqualTo(StateSegment(sitting, "SEDENTARY", 1_000, null, 0.9f))
        assertThat(s.transition(sitting, "SEDENTARY", 2_000)!!.start).isEqualTo(1_000L)
        s.transition(sitting, "STANDING", 5_000)
        s.transition(sitting, "SEDENTARY", 4_000)
        s.transition(bout, "BOUT", 1_500)
        assertThat(s.open(sitting)).isEqualTo(StateSegment(sitting, "SEDENTARY", 5_000, null, null))
        assertThat(s.overlapping(sitting, 0, 10_000).map { Triple(it.value, it.start, it.end) }).containsExactly(
            Triple("SEDENTARY", 1_000L, 5_000L), Triple("STANDING", 5_000L, 5_000L), Triple("SEDENTARY", 5_000L, null),
        ).inOrder()
        assertThat(s.allOpen().map { it.state }).containsExactly(sitting, bout)

        assertThat(s.transition(sitting, null, 9_000)).isNull()
        assertThat(s.open(sitting)).isNull()
        assertThat(s.allOpen().map { it.state }).containsExactly(bout)
        assertThat(s.closedEndingIn(sitting, 5_000, 9_001).map { it.value to it.end })
            .containsExactly("SEDENTARY" to 5_000L, "STANDING" to 5_000L, "SEDENTARY" to 9_000L).inOrder()
        assertThat(s.closedEndingIn(sitting, 5_001, 9_000)).isEmpty()
        assertThat(s.overlapping(sitting, 9_000, 10_000)).isEmpty()
        assertThat(s.overlapping(bout, 0, 1_500)).isEmpty()
        assertThat(s.overlapping(bout, 0, 1_501)).hasSize(1)
    }

    @Test
    fun `segments are deleted only when they lie inside the range`() = runTest {
        val s = storage.stores.segments
        s.transition(sitting, "SEDENTARY", 1_000)
        s.transition(sitting, "STANDING", 2_000)
        s.transition(sitting, "ACTIVE", 3_000)
        s.deleteBetween(1_500, 3_500)
        assertThat(s.overlapping(sitting, 0, 10_000).map { it.value }).containsExactly("SEDENTARY", "ACTIVE").inOrder()
    }

    @Test
    fun `points are kept per metric in time order and queried half-open`() = runTest {
        val p = storage.stores.points
        p.add(MetricPoint(metric, 2_000, 2.0))
        p.add(MetricPoint(metric, 1_000, 1.0))
        p.add(MetricPoint(MetricId("hydration.deficit"), 1_500, 9.0))
        p.add(MetricPoint(metric, 3_000, 3.0))
        assertThat(p.query(metric, 1_000, 3_000).map { it.value }).containsExactly(1.0, 2.0).inOrder()
        p.deleteBetween(0, 1_001)
        assertThat(p.query(metric, 0, 10_000).map { it.at }).containsExactly(2_000L, 3_000L).inOrder()
        assertThat(p.query(MetricId("hydration.deficit"), 0, 10_000)).hasSize(1)
    }

    @Test
    fun `every write is announced on the change feed`() = runTest {
        val changes = mutableListOf<DataChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { storage.stores.changes.collect { changes += it } }
        storage.stores.events.append(event("hydration.intake", 1_000))
        storage.stores.segments.transition(sitting, "SEDENTARY", 1_000)
        storage.stores.points.add(MetricPoint(metric, 1_000, 1.0))
        storage.stores.events.deleteBetween(0, 10)
        assertThat(changes).containsExactly(
            DataChange.EventAppended("hydration.intake"), DataChange.SegmentChanged(sitting), DataChange.PointAdded(metric), DataChange.Cleared,
        ).inOrder()
    }

    @Test
    fun `pending reminders round-trip with their full request`() = runTest {
        val store = storage.pendingReminders
        val request = ReminderRequest(
            key = "bout", category = "sedentary.break", trigger = Trigger.At(5_000),
            content = ReminderContent(
                LocalizedText.of("Stand up", "Steh auf", "站起来"), LocalizedText.verbatim("45 min"),
                mergeHint = mapOf("hydration.drink" to ReminderContent(LocalizedText.verbatim("Both"), LocalizedText.verbatim("Both body"))),
            ),
            actions = listOf(
                ReminderAction.Snooze("snooze", LocalizedText.verbatim("Later"), 15.minutes),
                ReminderAction.Invoke("add", LocalizedText.verbatim("+250 ml"), "intake", buildJsonObject { put("ml", 250) }),
            ),
            expiresAfter = 30.minutes, context = mapOf("boutMs" to JsonPrimitive(2_700_000L)),
        )
        val pending = PersistedReminder("r1", PluginId("sedentary"), request, requestedAt = 5_000, dueAt = 6_000)
        store.put(pending)
        store.put(pending.copy(id = "r2", shownAt = 6_000, notificationId = 42, visible = true))
        store.put(pending.copy(dueAt = 7_000))
        assertThat(store.loadAll().sortedBy { it.id }).containsExactly(pending.copy(dueAt = 7_000), pending.copy(id = "r2", shownAt = 6_000, notificationId = 42, visible = true)).inOrder()
        store.remove("r1")
        assertThat(store.loadAll().map { it.id }).containsExactly("r2")
    }

    @Test
    fun `key-value data are private per plugin`() = runTest {
        val a = storage.keyValues.forPlugin(PluginId("sedentary"))
        val b = storage.keyValues.forPlugin(PluginId("hydration"))
        a.set("last", JsonPrimitive(1))
        b.set("last", buildJsonObject { put("x", 2) })
        assertThat(a.get("last")).isEqualTo(JsonPrimitive(1))
        assertThat(b.get("last")).isEqualTo(buildJsonObject { put("x", 2) })
        a.set("last", null)
        assertThat(a.get("last")).isNull()
        assertThat(storage.keyValues.forPlugin(PluginId("sedentary")).get("missing")).isNull()
    }
}
