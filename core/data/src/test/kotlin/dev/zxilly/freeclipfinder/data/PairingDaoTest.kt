package dev.zxilly.freeclipfinder.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PairingDaoTest {
    @Test fun migrationRetainsExistingPairingRows() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "migration-pairing.db"
        val legacy = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null)
        try {
            legacy.execSQL(
                """CREATE TABLE pairing_keys (
        fid TEXT NOT NULL PRIMARY KEY, sn TEXT NOT NULL, mac TEXT NOT NULL, mkTO TEXT NOT NULL,
        n TEXT NOT NULL, r TEXT NOT NULL, bindTime INTEGER NOT NULL, pairingTime INTEGER NOT NULL,
        productId TEXT NOT NULL, displayName TEXT NOT NULL)"""
            )
            legacy.execSQL("CREATE INDEX index_pairing_keys_sn ON pairing_keys (sn)")
            legacy.execSQL("CREATE INDEX index_pairing_keys_mac ON pairing_keys (mac)")
            legacy.execSQL("INSERT INTO pairing_keys VALUES ('fid','sn','mac','mkTO','n','r',100,110,'id','FreeClip')")
            legacy.version = 1
        } finally {
            legacy.close()
        }
        val db = Room.databaseBuilder(context, PairingDatabase::class.java, name)
            .addMigrations(PairingDatabase.MIGRATION_1_2).build()
        try {
            val row = db.keys().byId("sn", "owner").single()
            assertEquals("mkTO", row.mkTO)
            assertNull(row.keyP)
            assertNull(row.skc)
            assertNull(row.mkOs)
            assertEquals(110L, row.pairingTime)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test fun upsertsLooksUpBySerialAndDeletesInMemory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, PairingDatabase::class.java).build()
        try {
            val keys = db.keys()
            val initial = PairingKeyEntity(
                "fid", "sn", "00:11:22:33:44:55", "encrypted-mkTO",
                "encrypted-n", "encrypted-r", 100, 110, "product", "FreeClip 2",
                uid = "uid", keyP = "encrypted-keyP", skc = "encrypted-skc", mkOs = "encrypted-mkOs", ownerId = "owner"
            )
            assertTrue(keys.all().isEmpty())
            keys.put(listOf(initial, initial.copy(fid = "second", sn = "other", pairingTime = 120)))
            assertEquals(initial, keys.byId("sn", "owner").single())
            assertTrue(keys.byId("sn", "another").isEmpty())
            assertEquals(120L, keys.previousPairingTime("uid", "owner", "sn"))
            assertNull(keys.previousPairingTime("uid", "another", "sn"))
            val changed = initial.copy(bindTime = 200, mkTO = "replacement-ciphertext")
            keys.put(listOf(changed))
            assertEquals(changed, keys.byId("fid", "owner").single())
            assertEquals(listOf("fid", "second"), keys.all().map(PairingKeyEntity::fid))
            keys.delete("fid")
            keys.delete("fid")
            assertTrue(keys.byId("sn", "owner").isEmpty())
            assertEquals("second", keys.all().single().fid)
        } finally {
            db.close()
        }
    }
}
