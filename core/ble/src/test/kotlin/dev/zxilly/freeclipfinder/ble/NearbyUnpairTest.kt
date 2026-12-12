package dev.zxilly.freeclipfinder.ble

import dev.zxilly.freeclipfinder.model.ProtocolException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class NearbyUnpairTest {
    @Test
    fun successfulUnpairWithoutRetainedSessionDoesNotTimeOut() = runTest {
        var calls = 0
        val command: suspend () -> Any? = {
            calls++
            null
        }
        awaitNearbyUnpair { command() }
        assertEquals(1, calls)
    }

    @Test
    fun stalledUnpairStillReportsTimeout() = runTest {
        val error = runCatching {
            awaitNearbyUnpair { delay(8_001) }
        }.exceptionOrNull()
        assertEquals("BLE_TIMEOUT", (error as ProtocolException).code)
    }
}
