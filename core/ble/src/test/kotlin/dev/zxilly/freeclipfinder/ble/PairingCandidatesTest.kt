package dev.zxilly.freeclipfinder.ble

import dev.zxilly.freeclipfinder.protocol.OfflineFindInfo
import dev.zxilly.freeclipfinder.protocol.OfflineFindSwitchState
import org.junit.Assert.assertEquals
import org.junit.Test

class PairingCandidatesTest {
    @Test
    fun rankFreeClipAndFindAheadOfStrongerUnidentifiedBroadcasts() {
        val nearby = emptyList<Earbud>()
            .withCandidate(Earbud("A", "Huawei", -22))
            .withCandidate(Earbud("B", "Huawei", -33, advertisesFind = true))
            .withCandidate(Earbud("C", "FreeClip 2", -66))
            .withCandidate(Earbud("D", "FreeClip 2", -24, connectable = false))
        assertEquals(listOf("C", "B", "A"), nearby.map { it.address })
    }

    @Test
    fun repeatedAdvertisementRetainsNameAndServiceAndUpdatesSignal() {
        val list = emptyList<Earbud>()
            .withCandidate(Earbud("A", "FreeClip 2", -75))
            .withCandidate(Earbud("A", "HUAWEI Find (A)", -30, advertisesFind = true))
            .withCandidate(Earbud("A", "FreeClip 2", -40))
        assertEquals(listOf(Earbud("A", "FreeClip 2", -40, advertisesFind = true)), list)
    }

    @Test
    fun activationNeedsReadyCaseAndValidFindAddress() {
        val info = OfflineFindInfo("01:02:03:04:05:06", readyStatus = 0)
        val snapshot = OfflineFindSnapshot("A", "FreeClip", info, null)
        assertEquals(Preflight.READY, snapshot.preflight())
        assertEquals(Preflight.OPEN_CASE, snapshot.copy(info = info.copy(readyStatus = 1)).preflight())
        assertEquals(Preflight.REFRESH, snapshot.copy(info = info.copy(findNetworkMac = "00:00:00:00:00:00")).preflight())
        assertEquals(Preflight.TURN_ON, snapshot.copy(switchState = OfflineFindSwitchState()).preflight())
    }
}
