package com.yusuaois.stillalive.core.database

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope

/** Factories for the app's persistent stores, so the app module needs no Room/DataStore APIs. */
object Databases {
    /**
     * Opens `config.db`. Schema changes come with (auto-)migrations so the dashboard layout survives updates;
     * destructive migration is only the fallback for downgrades and unknown versions.
     */
    internal fun config(context: Context): ConfigDatabase =
        Room.databaseBuilder(context, ConfigDatabase::class.java, ConfigDatabase.FILE).fallbackToDestructiveMigration(dropAllTables = true).build()

    fun settings(context: Context, scope: CoroutineScope): DataStoreSettingsStore =
        DataStoreSettingsStore(PreferenceDataStoreFactory.create(scope = scope) { context.preferencesDataStoreFile("settings") })
}

/** The realm-independent configuration stores backed by `config.db` (one instance per process). */
class ConfigStores(context: Context, scope: CoroutineScope, logWriter: CoroutineDispatcher) {
    private val db = Databases.config(context)
    val dashboard = RoomDashboardStore(db, scope)
    val enablement = RoomPluginEnablementStore(db, scope)
    val scripts = RoomScriptStore(db, scope)
    val scriptLogs = RoomScriptLogStore(db, scope, logWriter)

    /** Completes once layout, enablement and scripts have been read (start the LIVE session only afterwards). */
    suspend fun awaitReady() {
        dashboard.awaitReady()
        enablement.awaitReady()
        scripts.awaitReady()
    }
}
