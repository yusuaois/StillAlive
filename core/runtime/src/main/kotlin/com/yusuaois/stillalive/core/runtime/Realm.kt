package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.datahub.store.InMemoryStores
import com.yusuaois.stillalive.core.datahub.store.RealmStores
import com.yusuaois.stillalive.core.notify.InMemoryPendingReminderStore
import com.yusuaois.stillalive.core.notify.PendingReminderStore
import com.yusuaois.stillalive.core.pluginhost.InMemoryKeyValueStores
import com.yusuaois.stillalive.core.pluginhost.KeyValueStoreFactory

/** Data realms: LIVE data are never touched by a replay. */
enum class Realm { LIVE, REPLAY }

enum class SessionState { CREATED, STARTING, PRE_ROLL, RUNNING, STOPPING, STOPPED }

/** Everything a session persists in its realm. */
interface RealmStorage {
    val realm: Realm
    val stores: RealmStores
    val pendingReminders: PendingReminderStore
    val keyValues: KeyValueStoreFactory

    /** Releases the storage (REPLAY: the in-memory database is dropped). */
    suspend fun close()
}

/** Port: LIVE opens the persistent database, REPLAY fresh in-memory stores for every replay run. */
fun interface RealmStoresFactory {
    suspend fun open(realm: Realm): RealmStorage
}

/**
 * Pure in-memory storage of one realm: REPLAY in the app (no database executors, so the history pre-roll can wait for
 * exact quiescence) and both realms in JVM tests.
 */
class InMemoryRealmStorage(override val realm: Realm) : RealmStorage {
    override val stores = InMemoryStores()
    override val pendingReminders = InMemoryPendingReminderStore()
    override val keyValues = InMemoryKeyValueStores()
    override suspend fun close() = Unit
}

/** For JVM tests: LIVE data persist in memory across sessions, REPLAY data are fresh for every run. */
class InMemoryRealmStoresFactory : RealmStoresFactory {
    private val live: RealmStorage = InMemoryRealmStorage(Realm.LIVE)

    var replayRuns = 0
        private set

    override suspend fun open(realm: Realm): RealmStorage = when (realm) {
        Realm.LIVE -> live
        Realm.REPLAY -> InMemoryRealmStorage(Realm.REPLAY).also { replayRuns++ }
    }
}
