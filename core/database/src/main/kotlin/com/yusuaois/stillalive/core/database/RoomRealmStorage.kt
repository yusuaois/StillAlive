package com.yusuaois.stillalive.core.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import com.yusuaois.stillalive.core.datahub.store.DataChange
import com.yusuaois.stillalive.core.datahub.store.EventStore
import com.yusuaois.stillalive.core.datahub.store.PointStore
import com.yusuaois.stillalive.core.datahub.store.RealmStores
import com.yusuaois.stillalive.core.datahub.store.SegmentStore
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.MetricPoint
import com.yusuaois.stillalive.core.model.data.StateSegment
import com.yusuaois.stillalive.core.model.id.EventType
import com.yusuaois.stillalive.core.model.id.MetricId
import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.model.id.StateId
import com.yusuaois.stillalive.core.model.json.ModelJson
import com.yusuaois.stillalive.core.model.query.EventFilter
import com.yusuaois.stillalive.core.notify.PendingReminderStore
import com.yusuaois.stillalive.core.notify.PersistedReminder
import com.yusuaois.stillalive.core.pluginapi.KeyValueStore
import com.yusuaois.stillalive.core.pluginhost.KeyValueStoreFactory
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RealmStorage
import com.yusuaois.stillalive.core.runtime.InMemoryRealmStorage
import com.yusuaois.stillalive.core.runtime.RealmStoresFactory
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Room implementation of the realm storage ports; passes the same contract suite as the in-memory stores. */
class RoomRealmStorage(
    private val db: DataDatabase,
    override val realm: Realm,
    private val closeOnRelease: Boolean,
) : RealmStorage {

    private val json = ModelJson
    private val changeFlow = MutableSharedFlow<DataChange>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override val stores: RealmStores = object : RealmStores {
        override val events: EventStore = RoomEvents()
        override val segments: SegmentStore = RoomSegments()
        override val points: PointStore = RoomPoints()
        override val changes: Flow<DataChange> = changeFlow.asSharedFlow()
    }

    override val pendingReminders: PendingReminderStore = object : PendingReminderStore {
        override suspend fun loadAll(): List<PersistedReminder> =
            db.pendingReminders().all().map { json.decodeFromString(PersistedReminder.serializer(), it.json) }

        override suspend fun put(reminder: PersistedReminder) = db.pendingReminders().upsert(
            PendingReminderEntity(reminder.id, reminder.plugin.value, json.encodeToString(PersistedReminder.serializer(), reminder)),
        )

        override suspend fun remove(id: String) = db.pendingReminders().delete(id)
    }

    override val keyValues: KeyValueStoreFactory = KeyValueStoreFactory { owner ->
        object : KeyValueStore {
            override suspend fun get(key: String): JsonElement? =
                db.keyValues().get(owner.value, key)?.let { json.parseToJsonElement(it) }

            override suspend fun set(key: String, value: JsonElement?) {
                if (value == null) db.keyValues().delete(owner.value, key)
                else db.keyValues().put(KeyValueEntity(owner.value, key, value.toString()))
            }
        }
    }

    override suspend fun close() {
        if (closeOnRelease) db.close()
    }

    private inner class RoomEvents : EventStore {
        override suspend fun append(event: Event): Event {
            val id = db.events().insert(
                EventEntity(type = event.type.value, at = event.at, source = event.source.value, payload = event.payload.toString()),
            )
            changeFlow.tryEmit(DataChange.EventAppended(event.type.value))
            return event.copy(id = id)
        }

        override suspend fun query(filter: EventFilter?, from: Long, to: Long, limit: Int, newestFirst: Boolean): List<Event> {
            val sql = StringBuilder("SELECT * FROM events WHERE at >= ? AND at < ?")
            val args = mutableListOf<Any>(from, to)
            if (filter != null) {
                if (filter.isPrefix) {
                    val prefix = filter.type.removeSuffix("*")
                    sql.append(" AND substr(type, 1, ?) = ?")
                    args += prefix.length
                    args += prefix
                } else {
                    sql.append(" AND type = ?")
                    args += filter.type
                }
            }
            val direction = if (newestFirst) "DESC" else "ASC"
            sql.append(" ORDER BY at $direction, id $direction")
            val sqlLimit = filter?.where.isNullOrEmpty() && limit != Int.MAX_VALUE
            if (sqlLimit) {
                sql.append(" LIMIT ?")
                args += limit
            }
            val rows = db.events().query(SimpleSQLiteQuery(sql.toString(), args.toTypedArray())).map { it.toEvent() }
            return if (filter != null && filter.where.isNotEmpty()) rows.filter(filter::matches).take(limit) else rows
        }

        override suspend fun deleteBetween(from: Long, to: Long) {
            db.events().deleteBetween(from, to)
            changeFlow.tryEmit(DataChange.Cleared)
        }

        override suspend fun get(id: Long): Event? = db.events().get(id)?.toEvent()

        override suspend fun update(id: Long, at: Long, payload: JsonObject): Event? {
            if (db.events().update(id, at, payload.toString()) == 0) return null
            val updated = db.events().get(id)?.toEvent() ?: return null
            changeFlow.tryEmit(DataChange.EventChanged(updated.type.value))
            return updated
        }

        override suspend fun delete(id: Long): Event? {
            val existing = db.events().get(id)?.toEvent() ?: return null
            db.events().delete(id)
            changeFlow.tryEmit(DataChange.EventChanged(existing.type.value))
            return existing
        }
    }

    private inner class RoomSegments : SegmentStore {
        override suspend fun transition(state: StateId, value: String?, at: Long, confidence: Float?): StateSegment? {
            val opened = db.segments().transition(state.value, value, at, confidence)?.toSegment()
            changeFlow.tryEmit(DataChange.SegmentChanged(state))
            return opened
        }

        override suspend fun open(state: StateId): StateSegment? = db.segments().open(state.value)?.toSegment()
        override suspend fun allOpen(): List<StateSegment> = db.segments().allOpen().map { it.toSegment() }
        override suspend fun overlapping(state: StateId, from: Long, to: Long): List<StateSegment> =
            db.segments().overlapping(state.value, from, to).map { it.toSegment() }

        override suspend fun closedEndingIn(state: StateId, from: Long, to: Long): List<StateSegment> =
            db.segments().closedEndingIn(state.value, from, to).map { it.toSegment() }

        override suspend fun deleteBetween(from: Long, to: Long) {
            db.segments().deleteBetween(from, to)
            changeFlow.tryEmit(DataChange.Cleared)
        }
    }

    private inner class RoomPoints : PointStore {
        override suspend fun add(point: MetricPoint) {
            db.points().insert(PointEntity(metric = point.metric.value, at = point.at, value = point.value))
            changeFlow.tryEmit(DataChange.PointAdded(point.metric))
        }

        override suspend fun query(metric: MetricId, from: Long, to: Long): List<MetricPoint> =
            db.points().query(metric.value, from, to).map { MetricPoint(MetricId(it.metric), it.at, it.value) }

        override suspend fun deleteBetween(from: Long, to: Long) {
            db.points().deleteBetween(from, to)
            changeFlow.tryEmit(DataChange.Cleared)
        }
    }

    private fun EventEntity.toEvent() = Event(
        id = id, type = EventType(type), at = at, source = PluginId(source),
        payload = json.decodeFromString(JsonObject.serializer(), payload),
    )

    private fun SegmentEntity.toSegment() = StateSegment(StateId(state), value, start, end, confidence)
}

/**
 * LIVE opens the persistent `data-live.db` once per process. REPLAY gets fresh pure-Kotlin in-memory stores per run,
 * so the history pre-roll can wait for exact quiescence; a shared contract suite keeps both equivalent.
 */
class RoomRealmStoresFactory(private val context: Context) : RealmStoresFactory {
    private val live: DataDatabase by lazy {
        Room.databaseBuilder(context, DataDatabase::class.java, DataDatabase.LIVE_FILE).fallbackToDestructiveMigration(dropAllTables = true).build()
    }

    override suspend fun open(realm: Realm): RealmStorage = when (realm) {
        Realm.LIVE -> RoomRealmStorage(live, Realm.LIVE, closeOnRelease = false)
        Realm.REPLAY -> InMemoryRealmStorage(Realm.REPLAY)
    }
}
