package com.yusuaois.stillalive.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery

@Entity(tableName = "events", indices = [Index("at"), Index("type", "at")])
data class EventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String,
    val at: Long,
    val source: String,
    val payload: String,
)

@Entity(tableName = "segments", indices = [Index("state", "start_at"), Index("state", "end_at"), Index("end_at")])
data class SegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val state: String,
    val value: String,
    @ColumnInfo(name = "start_at") val start: Long,
    @ColumnInfo(name = "end_at") val end: Long?,
    val confidence: Float?,
)

@Entity(tableName = "points", indices = [Index("metric", "at"), Index("at")])
data class PointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val metric: String,
    val at: Long,
    val value: Double,
)

@Entity(tableName = "pending_reminders")
data class PendingReminderEntity(
    @PrimaryKey val id: String,
    val plugin: String,
    val json: String,
)

@Entity(tableName = "plugin_kv", primaryKeys = ["owner", "key"])
data class KeyValueEntity(val owner: String, val key: String, val value: String)

@Dao
interface EventDao {
    @Insert
    suspend fun insert(event: EventEntity): Long

    @RawQuery
    suspend fun query(query: SupportSQLiteQuery): List<EventEntity>

    @Query("DELETE FROM events WHERE at >= :from AND at < :to")
    suspend fun deleteBetween(from: Long, to: Long)

    @Query("SELECT * FROM events WHERE id = :id")
    suspend fun get(id: Long): EventEntity?

    @Query("UPDATE events SET at = :at, payload = :payload WHERE id = :id")
    suspend fun update(id: Long, at: Long, payload: String): Int

    @Query("DELETE FROM events WHERE id = :id")
    suspend fun delete(id: Long): Int
}

@Dao
abstract class SegmentDao {
    @Query("SELECT * FROM segments WHERE state = :state AND end_at IS NULL ORDER BY start_at DESC, id DESC LIMIT 1")
    abstract suspend fun open(state: String): SegmentEntity?

    @Query("SELECT * FROM segments WHERE end_at IS NULL ORDER BY state")
    abstract suspend fun allOpen(): List<SegmentEntity>

    @Query("SELECT * FROM segments WHERE state = :state AND start_at < :to AND (end_at IS NULL OR end_at > :from) ORDER BY start_at, id")
    abstract suspend fun overlapping(state: String, from: Long, to: Long): List<SegmentEntity>

    @Query("SELECT * FROM segments WHERE state = :state AND end_at IS NOT NULL AND end_at >= :from AND end_at < :to ORDER BY end_at, start_at, id")
    abstract suspend fun closedEndingIn(state: String, from: Long, to: Long): List<SegmentEntity>

    @Query("DELETE FROM segments WHERE start_at >= :from AND COALESCE(end_at, 9223372036854775807) <= :to")
    abstract suspend fun deleteBetween(from: Long, to: Long)

    @Query("UPDATE segments SET end_at = :end WHERE id = :id")
    protected abstract suspend fun close(id: Long, end: Long)

    @Insert
    protected abstract suspend fun insert(segment: SegmentEntity): Long

    /** SegmentStore.transition, atomically (same semantics as the in-memory store). */
    @Transaction
    open suspend fun transition(state: String, value: String?, at: Long, confidence: Float?): SegmentEntity? {
        val open = open(state)
        if (open != null && open.value == value) return open
        if (open != null) close(open.id, maxOf(at, open.start))
        if (value == null) return null
        val segment = SegmentEntity(state = state, value = value, start = maxOf(at, open?.start ?: at), end = null, confidence = confidence)
        return segment.copy(id = insert(segment))
    }
}

@Dao
interface PointDao {
    @Insert
    suspend fun insert(point: PointEntity): Long

    @Query("SELECT * FROM points WHERE metric = :metric AND at >= :from AND at < :to ORDER BY at, id")
    suspend fun query(metric: String, from: Long, to: Long): List<PointEntity>

    @Query("DELETE FROM points WHERE at >= :from AND at < :to")
    suspend fun deleteBetween(from: Long, to: Long)
}

@Dao
interface PendingReminderDao {
    @Query("SELECT * FROM pending_reminders")
    suspend fun all(): List<PendingReminderEntity>

    @Upsert
    suspend fun upsert(entity: PendingReminderEntity)

    @Query("DELETE FROM pending_reminders WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface KeyValueDao {
    @Query("SELECT value FROM plugin_kv WHERE owner = :owner AND `key` = :key")
    suspend fun get(owner: String, key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: KeyValueEntity)

    @Query("DELETE FROM plugin_kv WHERE owner = :owner AND `key` = :key")
    suspend fun delete(owner: String, key: String)
}

/**
 * The data of one realm: LIVE in `data-live.db`, REPLAY in memory, recreated for every replay run. There is
 * deliberately no table for raw sensor data (L0/L1); it stays in memory unless the user enables recording.
 */
@Database(
    entities = [EventEntity::class, SegmentEntity::class, PointEntity::class, PendingReminderEntity::class, KeyValueEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class DataDatabase : RoomDatabase() {
    abstract fun events(): EventDao
    abstract fun segments(): SegmentDao
    abstract fun points(): PointDao
    abstract fun pendingReminders(): PendingReminderDao
    abstract fun keyValues(): KeyValueDao

    companion object {
        const val LIVE_FILE = "data-live.db"
    }
}
