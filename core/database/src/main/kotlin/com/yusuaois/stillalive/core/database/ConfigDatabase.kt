package com.yusuaois.stillalive.core.database

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "dashboard_widgets", primaryKeys = ["owner", "widget_id"])
data class WidgetEntity(
    val owner: String,
    @androidx.room.ColumnInfo(name = "widget_id") val widgetId: String,
    val position: Int,
    val spec: String,
)

/** Schema v1–2 marker that all defaults of an owner were added; kept to migrate to [SeededWidgetEntity]. */
@Entity(tableName = "dashboard_seeded")
data class SeededEntity(@PrimaryKey val owner: String)

/** One row per default widget that was added once (schema v3). */
@Entity(tableName = "dashboard_seeded_widgets", primaryKeys = ["owner", "widget_id"])
data class SeededWidgetEntity(val owner: String, @androidx.room.ColumnInfo(name = "widget_id") val widgetId: String)

@Entity(tableName = "plugin_enablement")
data class EnablementEntity(@PrimaryKey val plugin: String, val enabled: Boolean)

@Dao
abstract class DashboardDao {
    @Query("SELECT * FROM dashboard_widgets ORDER BY position, owner, widget_id")
    abstract fun observe(): Flow<List<WidgetEntity>>

    @Query("SELECT * FROM dashboard_widgets ORDER BY position, owner, widget_id")
    abstract suspend fun all(): List<WidgetEntity>

    @Query("SELECT COUNT(*) FROM dashboard_seeded WHERE owner = :owner")
    abstract suspend fun legacySeeded(owner: String): Int

    @Query("SELECT COUNT(*) FROM dashboard_seeded_widgets WHERE owner = :owner")
    abstract suspend fun seededWidgets(owner: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun markWidgetSeeded(entity: SeededWidgetEntity): Long

    /**
     * True the first time [widgetId] of [owner] is seeded. An owner with only a legacy `dashboard_seeded` row first gets
     * its old defaults recorded, so that widgets the user removed earlier do not come back.
     */
    @Transaction
    open suspend fun markSeeded(owner: String, widgetId: String): Boolean {
        if (seededWidgets(owner) == 0 && legacySeeded(owner) > 0) {
            LEGACY_DEFAULT_WIDGETS[owner].orEmpty().forEach { markWidgetSeeded(SeededWidgetEntity(owner, it)) }
        }
        return markWidgetSeeded(SeededWidgetEntity(owner, widgetId)) != -1L
    }

    @Upsert
    protected abstract suspend fun upsertAll(entities: List<WidgetEntity>)

    @Query("DELETE FROM dashboard_widgets")
    protected abstract suspend fun clear()

    /** Rewrites the whole layout with positions 0..n-1 (the layout is small). */
    @Transaction
    open suspend fun replaceAll(entities: List<WidgetEntity>) {
        clear()
        upsertAll(entities.mapIndexed { i, e -> e.copy(position = i) })
    }

    /** Read-modify-write of the layout in one transaction. */
    @Transaction
    open suspend fun update(transform: (List<WidgetEntity>) -> List<WidgetEntity>) {
        replaceAll(transform(all()))
    }
}

@Dao
interface EnablementDao {
    @Query("SELECT * FROM plugin_enablement")
    fun observe(): Flow<List<EnablementEntity>>

    @Upsert
    suspend fun upsert(entity: EnablementEntity)
}

/** A saved user script with the capabilities the user confirmed (JSON array of capability texts). */
@Entity(tableName = "scripts")
data class ScriptEntity(
    @PrimaryKey val id: String,
    val source: String,
    val granted: String,
    @androidx.room.ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Entity(tableName = "script_logs", indices = [androidx.room.Index("script_id")])
data class ScriptLogRow(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    @androidx.room.ColumnInfo(name = "script_id") val scriptId: String,
    val at: Long,
    val level: String,
    val message: String,
    val demo: Boolean,
)

@Dao
abstract class ScriptDao {
    @Query("SELECT * FROM scripts ORDER BY id")
    abstract fun observe(): Flow<List<ScriptEntity>>

    @Upsert
    abstract suspend fun upsert(entity: ScriptEntity)

    @Query("DELETE FROM scripts WHERE id = :id")
    abstract suspend fun delete(id: String)

    @Query("SELECT * FROM script_logs WHERE script_id = :scriptId ORDER BY seq DESC LIMIT :limit")
    abstract fun observeLog(scriptId: String, limit: Int): Flow<List<ScriptLogRow>>

    @Insert
    protected abstract suspend fun insertLog(row: ScriptLogRow)

    @Query("DELETE FROM script_logs WHERE script_id = :scriptId AND seq NOT IN (SELECT seq FROM script_logs WHERE script_id = :scriptId ORDER BY seq DESC LIMIT :keep)")
    protected abstract suspend fun trimLog(scriptId: String, keep: Int)

    @Query("DELETE FROM script_logs WHERE script_id = :scriptId")
    abstract suspend fun clearLog(scriptId: String)

    /** Appends to the ring buffer of one script. */
    @Transaction
    open suspend fun appendLog(row: ScriptLogRow, keep: Int) {
        insertLog(row)
        trimLog(row.scriptId, keep)
    }
}

/** Default widgets per owner in schema v2; an owner marked as seeded there had exactly these. */
internal val LEGACY_DEFAULT_WIDGETS: Map<String, List<String>> = mapOf(
    "core" to listOf("current-posture", "today-timeline"),
    "sedentary" to listOf("sedentary-bout", "sitting-today", "active-today", "sitting-week"),
    "hydration" to listOf("hydration-progress", "hydration-next", "hydration-quick-add"),
)

/**
 * Realm-independent configuration: dashboard layout, plugin enablement, user scripts with their granted capabilities,
 * and script logs. v2 added the script tables, v3 the per-widget seeding marks (auto-migrations).
 */
@Database(
    entities = [WidgetEntity::class, SeededEntity::class, SeededWidgetEntity::class, EnablementEntity::class, ScriptEntity::class, ScriptLogRow::class],
    version = 3,
    exportSchema = true,
    autoMigrations = [androidx.room.AutoMigration(from = 1, to = 2), androidx.room.AutoMigration(from = 2, to = 3)],
)
abstract class ConfigDatabase : RoomDatabase() {
    abstract fun dashboard(): DashboardDao
    abstract fun enablement(): EnablementDao
    abstract fun scripts(): ScriptDao

    companion object {
        const val FILE = "config.db"
    }
}
