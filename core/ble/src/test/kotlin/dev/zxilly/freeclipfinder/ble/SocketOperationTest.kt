package dev.zxilly.freeclipfinder.ble

import dev.zxilly.freeclipfinder.model.ProtocolException
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SocketOperationTest {
    @Test
    fun successfulQueryLeavesConnectionOpenForNextQuery() = runBlocking {
        var closed = false
        val result = socketOperation(Closeable { closed = true }, 5_000, "T") { "ready" }
        assertEquals("ready", result)
        assertTrue(!closed)
    }

    @Test
    fun cancellationClosesEvenDuringBlockingRead() = runBlocking {
        val entered = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val job = launch(Dispatchers.IO) {
            socketOperation(Closeable { closed.countDown() }, 60_000, "T") {
                entered.countDown()
                closed.await(3, TimeUnit.SECONDS)
            }
        }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertEquals(0L, closed.count)
    }

    @Test
    fun blockingConnectClosesOnTimeoutAndReportsPhase() = runBlocking(Dispatchers.IO) {
        val closed = CountDownLatch(1)
        val error = runCatching {
            socketOperation(Closeable { closed.countDown() }, 50, "SPP_CONNECT_TIMEOUT") {
                closed.await(3, TimeUnit.SECONDS)
            }
        }.exceptionOrNull()
        assertEquals("SPP_CONNECT_TIMEOUT", (error as ProtocolException).code)
        assertEquals(0L, closed.count)
    }
}
