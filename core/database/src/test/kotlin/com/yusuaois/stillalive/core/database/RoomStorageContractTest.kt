package com.yusuaois.stillalive.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.yusuaois.stillalive.core.runtime.Realm
import com.yusuaois.stillalive.core.runtime.RealmStorage
import com.yusuaois.stillalive.core.testing.RealmStorageContract
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Room stores pass the same contract suite as the in-memory stores. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RoomStorageContractTest : RealmStorageContract() {
    override fun create(): RealmStorage = RoomRealmStorage(
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), DataDatabase::class.java).allowMainThreadQueries().build(),
        Realm.REPLAY,
        closeOnRelease = true,
    )
}
