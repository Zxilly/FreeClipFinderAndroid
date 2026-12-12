package dev.zxilly.freeclipfinder.ble

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GattSetupTest {
    @Test
    fun missingMtuCallbackStillStartsDiscoveryOnce() = runTest {
        val setup = GattSetup<String>()
        var discoveries = 0
        val discovery = async {
            setup.discover({ true }) {
                discoveries++
                setup.services.complete("found")
            }
        }
        setup.connected.complete(Unit)
        assertEquals("found", discovery.await())
        assertEquals(2_000L, currentTime)
        setup.mtuReady.complete(Unit)
        assertEquals(1, discoveries)
    }

    @Test
    fun mtuBeforeTimeoutDoesNotAddDelay() = runTest {
        val setup = GattSetup<String>()
        setup.connected.complete(Unit)
        val discovery = async {
            setup.discover({ true }) { setup.services.complete("found") }
        }
        delay(40)
        assertFalse(discovery.isCompleted)
        setup.mtuReady.complete(Unit)
        assertEquals("found", discovery.await())
        assertEquals(40L, currentTime)
    }

    @Test
    fun missingConnectionCallbackFailsBeforeDiscovery() = runTest {
        val setup = GattSetup<String>()
        val error = runCatching { setup.discover({ error("not connected") }, { error("not connected") }) }.exceptionOrNull()
        assertEquals("GATT_CONNECT_TIMEOUT", (error as ProtocolException).code)
        assertEquals(10_000L, currentTime)
    }

    @Test
    fun disconnectAbortsPendingMtuRequest() = runTest {
        val setup = GattSetup<String>()
        setup.connected.complete(Unit)
        val failure = ProtocolException("GATT_CONNECTION_133", Problem.OFFLINE)
        setup.fail(failure)
        val error = runCatching { setup.discover({ true }, { error("disconnected") }) }.exceptionOrNull()
        assertEquals(failure.code, (error as ProtocolException).code)
        assertEquals(0L, currentTime)
    }

    @Test
    fun transientFailuresReleaseLinkAndBackOff() = runTest {
        var created = 0
        var closed = 0
        val result = connectWithRetry(3, {
            created++
            Closeable { closed++ }
        }) {
            if (created < 3) throw ProtocolException("GATT_CONNECTION_133", Problem.OFFLINE)
        }
        assertEquals(1_050L, currentTime)
        assertEquals(2, closed)
        result.close()
        assertEquals(3, closed)
    }

    @Test
    fun incompatibleServicePermissionAndCancellationNeverRetry() = runTest {
        for (failure in listOf(ProtocolException("GATT_SERVICE_0", Problem.OFFLINE), SecurityException(), CancellationException())) {
            var closed = 0
            val error = runCatching {
                connectWithRetry(3, { Closeable { closed++ } }) { throw failure }
            }.exceptionOrNull()
            assertTrue(error === failure)
            assertEquals(1, closed)
        }
    }
}
