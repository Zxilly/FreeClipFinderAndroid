package com.example.freeclipfinder.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PairingDaoTest {
  @Test fun upsertsLooksUpBySerialAndDeletesInMemory() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val db = Room.inMemoryDatabaseBuilder(context, PairingDatabase::class.java).build()
    try {
      val keys = db.keys()
      val initial = PairingKeyEntity("fid", "sn", "00:11:22:33:44:55", "encrypted-mkTO",
        "encrypted-n", "encrypted-r", 100, 110, "product", "FreeClip 2")
      assertTrue(keys.all().isEmpty())
      keys.put(listOf(initial, initial.copy(fid = "second", sn = "other", pairingTime = 120)))
      assertEquals(initial, keys.byId("sn").single())
      val changed = initial.copy(bindTime = 200, mkTO = "replacement-ciphertext")
      keys.put(listOf(changed))
      assertEquals(changed, keys.byId("fid").single())
      assertEquals(listOf("fid", "second"), keys.all().map(PairingKeyEntity::fid))
      keys.delete("fid")
      keys.delete("fid")
      assertTrue(keys.byId("sn").isEmpty())
      assertEquals("second", keys.all().single().fid)
    } finally {
      db.close()
    }
  }
}
