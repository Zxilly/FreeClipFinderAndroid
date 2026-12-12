package dev.zxilly.freeclipfinder.ble

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import java.io.Closeable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One coroutine owns the sequence. Callbacks only complete signals, so an unsolicited
 * or late MTU change cannot start service discovery a second time.
 */
internal class GattSetup<T : Any> {
    val connected = CompletableDeferred<Unit>()
    val mtuReady = CompletableDeferred<Unit>()
    val services = CompletableDeferred<T>()

    fun fail(error: ProtocolException) {
        connected.completeExceptionally(error)
        mtuReady.completeExceptionally(error)
        services.completeExceptionally(error)
    }

    suspend fun discover(requestMtu: () -> Boolean, startDiscovery: () -> Boolean): T {
        withTimeoutOrNull(10_000) { connected.await() }
            ?: throw ProtocolException("GATT_CONNECT_TIMEOUT", Problem.OFFLINE)
        if (requestMtu()) {
            // A few stacks accept the request but never report a new MTU.
            withTimeoutOrNull(2_000) { mtuReady.await() }
        }
        if (!startDiscovery()) throw ProtocolException("GATT_DISCOVER", Problem.OFFLINE)
        return withTimeoutOrNull(7_000) { services.await() }
            ?: throw ProtocolException("GATT_DISCOVERY_TIMEOUT", Problem.OFFLINE)
    }
}

// Only connection setup may be retried. The caller runs the pairing operation once.
internal suspend fun <T : Closeable> connectWithRetry(maxAttempts: Int, create: () -> T, connect: suspend (T) -> Unit): T {
    var attempt = 1
    while (true) {
        val link = create()
        try {
            connect(link)
            return link
        } catch (error: Exception) {
            link.close()
            if (attempt >= maxAttempts || error !is ProtocolException || error.problem != Problem.OFFLINE || error.code in incompatible) throw error
            // Give the Bluetooth stack time to release the failed GATT client.
            delay(350L * attempt++)
        }
    }
}

private val incompatible = setOf("GATT_SERVICE_0", "GATT_WRITE_CHARACTERISTIC", "GATT_NOTIFY_CHARACTERISTIC", "GATT_CCCD")
