package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.testing.RealmStorageContract

/** The in-memory stores of the JVM tests fulfil the same contract as the Room stores (`:core:database`). */
class InMemoryStorageContractTest : RealmStorageContract() {
    private val factory = InMemoryRealmStoresFactory()
    override fun create(): RealmStorage = kotlinx.coroutines.runBlocking { factory.open(Realm.REPLAY) }
}
