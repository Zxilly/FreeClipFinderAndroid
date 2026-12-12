package dev.zxilly.freeclipfinder.ble

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import java.io.Closeable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Called from Dispatchers.IO. BluetoothSocket.connect/read are blocking and do not
 * observe coroutine cancellation. Closing the socket interrupts both operations,
 * including when the caller cancels before the timeout.
 */
internal suspend fun <T : Any> socketOperation(socket: Closeable, timeoutMs: Long, timeoutCode: String, block: () -> T): T = withTimeoutOrNull(timeoutMs) {
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { runCatching { socket.close() } }
        continuation.resumeWith(runCatching(block))
    }
} ?: throw ProtocolException(timeoutCode, Problem.OFFLINE)
