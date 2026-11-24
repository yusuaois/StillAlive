package com.yusuaois.stillalive.core.notify

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.common.time.VirtualClock
import com.yusuaois.stillalive.core.common.time.WallTimeSource
import com.yusuaois.stillalive.core.datahub.DataCatalog
import com.yusuaois.stillalive.core.datahub.DataHub
import com.yusuaois.stillalive.core.datahub.store.InMemoryStores
import com.yusuaois.stillalive.core.model.data.DailyWindow
import com.yusuaois.stillalive.core.model.data.DndWindow
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.model.query.TimeRange
import com.yusuaois.stillalive.core.model.text.LocalizedText
import com.yusuaois.stillalive.core.pluginapi.ActionResult
import com.yusuaois.stillalive.core.pluginapi.PluginAction
import com.yusuaois.stillalive.core.pluginapi.Priority
import com.yusuaois.stillalive.core.pluginapi.ReminderAction
import com.yusuaois.stillalive.core.pluginapi.ReminderCategory
import com.yusuaois.stillalive.core.pluginapi.ReminderContent
import com.yusuaois.stillalive.core.pluginapi.ReminderRequest
import com.yusuaois.stillalive.core.pluginapi.Trigger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
class ReminderEngineTest {

    private val zone = ZoneId.of("Europe/Berlin")
    private fun t(time: String) = LocalDateTime.parse("2026-11-21T$time:00").atZone(zone).toInstant().toEpochMilli()

    private val sedentary = PluginId("sedentary")
    private val hydration = PluginId("hydration")
    private val categories = listOf(
        ReminderCategory("sedentary.break", LocalizedText.verbatim("Sitting breaks"), LocalizedText.verbatim("…")),
        ReminderCategory("hydration.drink", LocalizedText.verbatim("Drink reminders"), LocalizedText.verbatim("…")),
    ).associateBy { it.id }

    class FakePresenter : NotificationPresenter {
        val shown = mutableListOf<PresentedNotification>()
        val cancelled = mutableListOf<Int>()
        var blocked = false
        override suspend fun show(notification: PresentedNotification): DeliveryResult =
            if (blocked) DeliveryResult.Blocked("notifications_disabled") else DeliveryResult.Shown.also { shown += notification }
        override suspend fun cancel(notificationId: Int) { cancelled += notificationId }
        override suspend fun ensureChannels(categories: List<ReminderCategory>) = Unit
    }

    private object NoWait : WallTimeSource {
        override fun elapsedNanos() = 0L
        override suspend fun sleep(duration: Duration) = yield()
    }

    private inner class Harness(start: String, val scope: TestScope) {
        val clock = VirtualClock(t(start), zone)
        val hub = DataHub(clock, DataCatalog(), InMemoryStores(), { DailyWindow.parse("07:00", "23:00") }, NoWait)
        val presenter = FakePresenter()
        val routed = mutableListOf<Pair<PluginId, PluginAction>>()
        val store = InMemoryPendingReminderStore()
        private var nextId = 0
        var engine = newEngine()
        private var job = engine.start(scope.backgroundScope)

        private fun newEngine() = ReminderEngine(
            clock = clock, hub = hub, presenter = presenter,
            settings = { ReminderPolicySettings(listOf(DndWindow("Sleep", "22:00", "08:00")), minGapMs = 10 * 60_000, perCategoryPerHour = 4, mergeWindowMs = 10 * 60_000) },
            categories = categories::get,
            actionRouter = { p, a -> routed += p to a; ActionResult.Done },
            realm = "LIVE", idGenerator = { "r${++nextId}" }, store = store,
        )

        /** The process dies: the engine stops, domain time moves on without it. */
        fun kill() = job.cancel()

        /** A new process: a fresh engine restores from the store. */
        suspend fun revive() {
            engine = newEngine()
            engine.restore()
            job = engine.start(scope.backgroundScope)
            scope.runCurrent()
        }

        fun advanceTo(time: String) {
            val target = t(time)
            while (clock.now() < target) {
                clock.advanceTo(minOf(target, clock.now() + 1_000))
                scope.runCurrent()
            }
            scope.runCurrent()
        }

        suspend fun outcomes(kind: String): List<Event> =
            hub.events(EventFilter("core.reminder.$kind"), TimeRange.Today, 1_000)
    }

    private fun request(key: String, category: String, at: Long? = null, priority: Priority = Priority.NORMAL, title: String = key,
                        actions: List<ReminderAction> = emptyList(), mergeHint: Map<String, ReminderContent> = emptyMap(), expires: Duration? = null) =
        ReminderRequest(
            key = key, category = category, priority = priority,
            trigger = at?.let { Trigger.At(it) } ?: Trigger.Now,
            content = ReminderContent(LocalizedText.verbatim(title), LocalizedText.verbatim("$title body"), mergeHint),
            actions = actions, expiresAfter = expires,
            context = mapOf("boutMs" to JsonPrimitive(2_700_000)),
        )

    @Test
    fun `a reminder fires at its virtual time and every outcome carries a full context snapshot`() = runTest {
        val h = Harness("09:00", this)
        h.engine.schedule(sedentary, request("bout", "sedentary.break", at = t("09:32")))
        h.advanceTo("09:31")
        assertThat(h.presenter.shown).isEmpty()
        h.advanceTo("09:33")
        assertThat(h.presenter.shown).hasSize(1)
        val fired = h.outcomes("fired").single()
        assertThat(fired.at).isEqualTo(t("09:32"))
        val ctx = fired.payload.getValue("context").jsonObject
        assertThat(ctx.keys).containsAtLeast("localTime", "minuteOfDay", "dayOfWeek", "posture", "postureDurationMs", "screen", "charging", "remindersLastHour", "realm", "extras")
        assertThat(ctx.getValue("localTime").jsonPrimitive.content).isEqualTo("09:32")
        assertThat(ctx.getValue("extras").jsonObject.getValue("boutMs").jsonPrimitive.content).isEqualTo("2700000")
        assertThat(h.outcomes("scheduled")).hasSize(1)
        assertThat(h.outcomes("shown")).hasSize(1)
    }

    @Test
    fun `quiet hours defer to their end`() = runTest {
        val h = Harness("06:00", this)
        h.engine.schedule(hydration, request("drink", "hydration.drink"))
        h.advanceTo("07:59")
        assertThat(h.presenter.shown).isEmpty()
        assertThat(h.outcomes("deferred").single().payload.getValue("reason").jsonPrimitive.content).isEqualTo("quiet_hours")
        h.advanceTo("08:01")
        assertThat(h.outcomes("fired").single().at).isEqualTo(t("08:00"))
    }

    @Test
    fun `minimum gap and merging of near-simultaneous reminders`() = runTest {
        val h = Harness("10:00", this)
        val hint = mapOf("hydration.drink" to ReminderContent(LocalizedText.verbatim("Stand up and grab a glass of water"), LocalizedText.verbatim("Walk to the kitchen")))
        h.engine.schedule(sedentary, request("bout", "sedentary.break", at = t("10:30"), mergeHint = hint))
        h.engine.schedule(hydration, request("drink", "hydration.drink", at = t("10:36")))
        h.advanceTo("10:31")
        assertThat(h.presenter.shown).hasSize(1)
        assertThat(h.presenter.shown.single().title.english).isEqualTo("Stand up and grab a glass of water")
        assertThat(h.presenter.shown.single().reminderIds).hasSize(2)
        assertThat(h.outcomes("fired")).hasSize(2)
        h.engine.schedule(hydration, request("drink2", "hydration.drink", at = t("10:33")))
        h.advanceTo("10:39")
        assertThat(h.presenter.shown).hasSize(1)
        h.advanceTo("10:41")
        assertThat(h.presenter.shown).hasSize(2)
        assertThat(h.outcomes("deferred").map { it.payload.getValue("reason").jsonPrimitive.content }).contains("min_gap")
    }

    @Test
    fun `generic merge text when no plugin provides one`() = runTest {
        val h = Harness("10:00", this)
        h.engine.schedule(sedentary, request("bout", "sedentary.break", title = "Time to stand up"))
        h.engine.schedule(hydration, request("drink", "hydration.drink", title = "Have a drink"))
        h.advanceTo("10:01")
        val n = h.presenter.shown.single()
        assertThat(n.title.english).isEqualTo("2 reminders")
        assertThat(n.body.english).isEqualTo("Time to stand up · Have a drink")
    }

    @Test
    fun `per-category hourly cap`() = runTest {
        val h = Harness("10:00", this)
        for (i in 0 until 5) h.engine.schedule(sedentary, request("r$i", "sedentary.break", at = t("10:00") + i * 11 * 60_000L))
        h.advanceTo("10:59")
        assertThat(h.presenter.shown).hasSize(4)
        assertThat(h.outcomes("deferred").map { it.payload.getValue("reason").jsonPrimitive.content }).contains("category_rate")
        h.advanceTo("11:01")
        assertThat(h.presenter.shown).hasSize(5)
    }

    @Test
    fun `same key updates instead of duplicating, critical bypasses quiet hours`() = runTest {
        val h = Harness("23:00", this)
        h.engine.schedule(sedentary, request("bout", "sedentary.break", at = t("23:30")))
        h.engine.schedule(sedentary, request("bout", "sedentary.break", at = t("23:40")))
        assertThat(h.engine.active.value.filter { it.key == "bout" }).hasSize(1)
        h.engine.schedule(hydration, request("alarm", "hydration.drink", priority = Priority.CRITICAL))
        h.advanceTo("23:01")
        assertThat(h.presenter.shown.map { it.reminderIds.single() }).hasSize(1)
        assertThat(h.presenter.shown.single().priority).isEqualTo(Priority.CRITICAL)
    }

    @Test
    fun `auto-resolve removes the notification and records the latency`() = runTest {
        val h = Harness("09:30", this)
        h.engine.schedule(sedentary, request("bout", "sedentary.break"))
        h.advanceTo("09:30")
        val id = h.presenter.shown.single().notificationId
        h.advanceTo("09:33")
        h.engine.resolve(sedentary, "bout", "break_detected")
        assertThat(h.presenter.cancelled).contains(id)
        val resolved = h.outcomes("auto_resolved").single()
        assertThat(resolved.payload.getValue("latencyMs").jsonPrimitive.content).isEqualTo("180000")
    }

    @Test
    fun `snooze re-schedules, invoke routes to the plugin, dismiss and expiry are recorded`() = runTest {
        val h = Harness("10:00", this)
        val actions = listOf(
            ReminderAction.Snooze("snooze", LocalizedText.verbatim("Later"), 15.minutes),
            ReminderAction.Invoke("add_250", LocalizedText.verbatim("+250 ml"), "intake", JsonObject(mapOf("ml" to JsonPrimitive(250)))),
        )
        h.engine.schedule(hydration, request("drink", "hydration.drink", actions = actions))
        h.advanceTo("10:00")
        val first = h.presenter.shown.single().reminderIds.single()
        h.engine.onUserAction(first, "snooze")
        h.advanceTo("10:16")
        assertThat(h.presenter.shown).hasSize(2)
        h.engine.onUserAction(h.presenter.shown.last().reminderIds.single(), "add_250")
        assertThat(h.routed.single().second.name).isEqualTo("intake")
        assertThat(h.outcomes("action").map { it.payload.getValue("actionId").jsonPrimitive.content }).containsExactly("snooze", "add_250")

        h.engine.schedule(hydration, request("drink3", "hydration.drink", expires = 5.minutes))
        h.advanceTo("10:40")
        assertThat(h.outcomes("expired")).hasSize(1)
        h.engine.schedule(hydration, request("drink4", "hydration.drink"))
        h.advanceTo("10:51")
        h.engine.onUserAction(h.presenter.shown.last().reminderIds.single(), null)
        assertThat(h.outcomes("dismissed")).hasSize(1)
    }

    @Test
    fun `quiet hours suppress a reminder that would be stale by their end`() = runTest {
        val h = Harness("21:50", this)
        h.engine.schedule(hydration, request("late", "hydration.drink", at = t("22:30"), expires = 30.minutes))
        h.advanceTo("22:31")
        assertThat(h.presenter.shown).isEmpty()
        assertThat(h.outcomes("suppressed").single().payload.getValue("reason").jsonPrimitive.content).isEqualTo("quiet_hours")
        assertThat(h.engine.active.value).isEmpty()
    }

    @Test
    fun `after process death missed reminders are delivered late or expire, shown ones are restored`() = runTest {
        val h = Harness("10:00", this)
        h.engine.schedule(sedentary, request("visible", "sedentary.break"))
        h.advanceTo("10:00")
        h.engine.schedule(hydration, request("stale", "hydration.drink", at = t("10:30"), expires = 20.minutes))
        h.engine.schedule(sedentary, request("late", "sedentary.break", at = t("10:40")))
        h.kill()
        h.clock.advanceTo(t("11:00"))
        runCurrent()
        assertThat(h.presenter.shown).hasSize(1)

        h.revive()
        assertThat(h.outcomes("expired").single().payload.getValue("reason").jsonPrimitive.content).isEqualTo("missed")
        assertThat(h.presenter.shown).hasSize(2)
        assertThat(h.outcomes("fired").last().at).isEqualTo(t("11:00"))
        h.engine.resolve(sedentary, "visible", "break_detected")
        assertThat(h.outcomes("auto_resolved").single().payload.getValue("latencyMs").jsonPrimitive.content).isEqualTo("3600000")
    }

    @Test
    fun `rate limits survive a restart through the outcome log`() = runTest {
        val h = Harness("10:00", this)
        h.engine.schedule(sedentary, request("a", "sedentary.break"))
        h.advanceTo("10:01")
        h.kill()
        h.revive()
        h.engine.schedule(sedentary, request("b", "sedentary.break"))
        h.advanceTo("10:05")
        assertThat(h.presenter.shown).hasSize(1)
        assertThat(h.outcomes("deferred").single().payload.getValue("reason").jsonPrimitive.content).isEqualTo("min_gap")
    }

    @Test
    fun `shutdown removes the realm's visible notifications and keeps pending ones`() = runTest {
        val h = Harness("10:00", this)
        h.engine.schedule(sedentary, request("now", "sedentary.break"))
        h.engine.schedule(hydration, request("later", "hydration.drink", at = t("12:00")))
        h.advanceTo("10:01")
        val id = h.presenter.shown.single().notificationId
        h.engine.shutdown("realm_switch")
        assertThat(h.presenter.cancelled).contains(id)
        assertThat(h.outcomes("cancelled").single().payload.getValue("reason").jsonPrimitive.content).isEqualTo("realm_switch")
        assertThat(h.store.loadAll().map { it.request.key }).containsExactly("later")
    }

    private val sitActions = listOf(
        ReminderAction.Snooze("snooze", LocalizedText.verbatim("Snooze 10 min"), 10.minutes),
        ReminderAction.Acknowledge("ok", LocalizedText.verbatim("OK")),
    )
    private fun drinkActions(later: Duration = 15.minutes) = listOf(
        ReminderAction.Invoke("log", LocalizedText.verbatim("Log 250 ml"), "intake", JsonObject(mapOf("ml" to JsonPrimitive(250)))),
        ReminderAction.Snooze("later", LocalizedText.verbatim("Later (${later.inWholeMinutes} min)"), later),
        ReminderAction.Acknowledge("ignore", LocalizedText.verbatim("Ignore")),
    )

    private suspend fun Harness.mergedSitAndDrink(drink: List<ReminderAction> = drinkActions()): PresentedNotification {
        engine.schedule(sedentary, request("bout", "sedentary.break", at = t("10:30"), actions = sitActions))
        engine.schedule(hydration, request("drink", "hydration.drink", at = t("10:35"), actions = drink))
        advanceTo("10:31")
        return presenter.shown.single()
    }

    private suspend fun Harness.actionsBy(): List<Pair<String, String>> = outcomes("action").map {
        it.payload.getValue("pluginId").jsonPrimitive.content to it.payload.getValue("actionId").jsonPrimitive.content
    }

    @Test
    fun `merged - the main action, then Later and Ignore that every member supports`() = runTest {
        val h = Harness("10:00", this)
        val n = h.mergedSitAndDrink()
        assertThat(n.reminderIds).hasSize(2)
        assertThat(n.actions.map { it.actionId }).containsExactly("log", "later", "ignore").inOrder()
        assertThat(n.actions.map { it.reminderId }.distinct()).containsExactly(n.reminderIds[1])
        assertThat(n.actions.map { it.label.english }).containsExactly("Log 250 ml", "Later", "Ignore").inOrder()
    }

    @Test
    fun `merged - Later snoozes every member by its own duration and logs each`() = runTest {
        val h = Harness("10:00", this)
        val n = h.mergedSitAndDrink()
        h.engine.onUserAction(n.actions[1].reminderId, "later")
        assertThat(h.presenter.cancelled).contains(n.notificationId)
        assertThat(h.actionsBy()).containsExactly("hydration" to "later", "sedentary" to "snooze")
        val merged = h.outcomes("action").single { it.payload.getValue("pluginId").jsonPrimitive.content == "sedentary" }
        assertThat(merged.payload.getValue("reason").jsonPrimitive.content).isEqualTo("merged")
        val due = h.engine.active.value.associate { it.key to it.at }
        assertThat(due).containsExactly("bout", t("10:41"), "drink", t("10:46"))
        assertThat(h.engine.active.value.map { it.state }.distinct()).containsExactly("scheduled")
    }

    @Test
    fun `merged - Ignore acknowledges every member, Log only routes to its owner`() = runTest {
        val h = Harness("10:00", this)
        val n = h.mergedSitAndDrink(drinkActions(later = 10.minutes))
        assertThat(n.actions[1].label.english).isEqualTo("Later (10 min)")
        h.engine.onUserAction(n.actions[2].reminderId, "ignore")
        assertThat(h.actionsBy()).containsExactly("hydration" to "ignore", "sedentary" to "ok")
        assertThat(h.engine.active.value).isEmpty()

        h.advanceTo("11:00")
        val again = h.mergedSitAndDrinkAt("11:30", "11:35")
        h.engine.onUserAction(again.actions[0].reminderId, "log")
        assertThat(h.routed.single().second.name).isEqualTo("intake")
        assertThat(h.engine.active.value.single().state).isEqualTo("shown (hidden)")
        h.engine.resolve(sedentary, "bout", "break_detected")
        assertThat(h.outcomes("auto_resolved")).hasSize(1)
    }

    @Test
    fun `merged - no Later button when one member cannot be snoozed`() = runTest {
        val h = Harness("10:00", this)
        val followUp = drinkActions().filter { it.id != "later" }
        val n = h.mergedSitAndDrink(followUp)
        assertThat(n.actions.map { it.actionId }).containsExactly("log", "ignore").inOrder()
    }

    private suspend fun Harness.mergedSitAndDrinkAt(sit: String, drink: String): PresentedNotification {
        engine.schedule(sedentary, request("bout", "sedentary.break", at = t(sit), actions = sitActions))
        engine.schedule(hydration, request("drink", "hydration.drink", at = t(drink), actions = drinkActions()))
        advanceTo(sit)
        return presenter.shown.last()
    }

    @Test
    fun `blocked notifications are recorded`() = runTest {
        val h = Harness("10:00", this)
        h.presenter.blocked = true
        h.engine.schedule(hydration, request("drink", "hydration.drink"))
        h.advanceTo("10:01")
        assertThat(h.outcomes("blocked").single().payload.getValue("reason").jsonPrimitive.content).isEqualTo("notifications_disabled")
    }
}
