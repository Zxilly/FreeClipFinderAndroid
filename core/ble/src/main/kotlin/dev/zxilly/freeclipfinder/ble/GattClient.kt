package dev.zxilly.freeclipfinder.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.protocol.BleCommands
import dev.zxilly.freeclipfinder.protocol.BleFrameAssembler
import dev.zxilly.freeclipfinder.protocol.BleFrames
import dev.zxilly.freeclipfinder.protocol.BleSequence
import dev.zxilly.freeclipfinder.protocol.PairingCrypto
import dev.zxilly.freeclipfinder.protocol.PairingLink
import java.io.Closeable
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

data class Earbud(val address: String, val name: String, val rssi: Int)

@Singleton
@SuppressLint("MissingPermission")
class GattClient @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val connections = Mutex()

    fun scan() = callbackFlow {
        val scanner = adapter().bluetoothLeScanner ?: throw ProtocolException("BLE_DISABLED", Problem.OFFLINE)
        fun report(result: ScanResult) {
            val record = result.scanRecord
            val name = record?.deviceName ?: result.device.name
            val service = record?.serviceUuids?.any { it.uuid == SERVICE } == true
            if (service || name?.contains("FreeClip", ignoreCase = true) == true) {
                trySend(Earbud(result.device.address, name ?: "FreeClip", result.rssi))
            }
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = report(result)
            override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::report)
            override fun onScanFailed(errorCode: Int) {
                close(ProtocolException("BLE_SCAN_$errorCode", Problem.OFFLINE))
            }
        }
        scanner.startScan(emptyList(), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }

    suspend fun <T> use(address: String, block: suspend (Link) -> T): T = connections.withLock {
        val device = adapter().getRemoteDevice(address)
        // Fresh advertisements are short-lived: the peripheral may refuse or
        // drop the first LE connection attempt, so retry the link a few times
        // before reporting the device unreachable.
        var last: ProtocolException = ProtocolException("GATT_CONNECT", Problem.OFFLINE)
        repeat(3) { attempt ->
            val link = Link()
            try {
                return link.use { candidate ->
                    candidate.connect(context, device)
                    return@use block(candidate)
                }
            } catch (error: ProtocolException) {
                last = error
                android.util.Log.w("FinderGatt", "attempt ${attempt + 1} to $address failed: ${error.code}")
            }
        }
        throw last
    }

    private fun adapter(): BluetoothAdapter {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) throw ProtocolException("BLE_DISABLED", Problem.OFFLINE)
        return adapter
    }

    class Link :
        Closeable,
        PairingLink {
        private val sequence = BleSequence()
        private val crypto = PairingCrypto()
        private var connection: BluetoothGatt? = null
        private lateinit var writer: BluetoothGattCharacteristic
        private val services = CompletableDeferred<BluetoothGattService>()
        private val descriptorWritten = CompletableDeferred<Int>()
        private val writes = Channel<Int>(Channel.BUFFERED)
        private val notifications = Channel<ByteArray>(Channel.BUFFERED)

        @Volatile private var mtu = 23

        private val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                android.util.Log.i("FinderGatt", "state status=$status newState=$newState")
                if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    fail("GATT_CONNECTION_$status")
                } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                    // Discover immediately: gating discovery on the MTU exchange
                    // hangs on peripheral stacks that defer the MTU callback until
                    // after discovery has run.
                    discover(gatt)
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) this@Link.mtu = mtu
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                val service = if (status == BluetoothGatt.GATT_SUCCESS) gatt.getService(SERVICE) else null
                if (service == null) fail("GATT_SERVICE_$status") else services.complete(service)
            }

            override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                if (descriptor.uuid == CCCD) descriptorWritten.complete(status)
            }

            override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                if (characteristic.uuid == WRITE) writes.trySend(status)
            }

            override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
                if (characteristic.uuid == NOTIFY && notifications.trySend(value.copyOf()).isFailure) fail("BLE_NOTIFY_QUEUE")
            }

            @Deprecated("BluetoothGatt callback for API 24–32")
            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                onCharacteristicChanged(gatt, characteristic, characteristic.value ?: return)
            }
        }

        @Suppress("DEPRECATION")
        suspend fun connect(context: Context, device: BluetoothDevice) {
            connection = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: throw ProtocolException("GATT_CONNECT", Problem.OFFLINE)
            val service = waitFor("GATT_DISCOVERY_TIMEOUT") { services.await() }
            writer = service.getCharacteristic(WRITE) ?: throw ProtocolException("GATT_WRITE_CHARACTERISTIC", Problem.OFFLINE)
            val notify = service.getCharacteristic(NOTIFY) ?: throw ProtocolException("GATT_NOTIFY_CHARACTERISTIC", Problem.OFFLINE)
            val descriptor = notify.getDescriptor(CCCD) ?: throw ProtocolException("GATT_CCCD", Problem.OFFLINE)
            val gatt = checkNotNull(connection)
            if (!gatt.setCharacteristicNotification(notify, true) || !subscribe(gatt, descriptor)) {
                throw ProtocolException("GATT_SUBSCRIBE", Problem.OFFLINE)
            }
            val status = waitFor("GATT_SUBSCRIBE_TIMEOUT") { descriptorWritten.await() }
            if (status != BluetoothGatt.GATT_SUCCESS) throw ProtocolException("GATT_SUBSCRIBE_$status", Problem.OFFLINE)
            // Best effort only: a larger MTU means fewer writes for large frames,
            // and the link works at any MTU because frames chunk per write.
            connection?.requestMtu(512)
        }

        override suspend fun send(command: Int, payload: ByteArray, key: ByteArray) {
            writeCommand(command, payload, key)
        }

        override suspend fun exchange(command: Int, payload: ByteArray, key: ByteArray?): ByteArray {
            writeCommand(command, payload, key)
            val expected = if (key == null) command else BleCommands.RECEIVE_RESULT
            return waitFor("BLE_REPLY_TIMEOUT") {
                val assembler = BleFrameAssembler()
                var result: ByteArray? = null
                while (result == null) {
                    val response = assembler.accept(notifications.receive()) ?: continue
                    if (response.command != expected) continue
                    val plain = BleFrames.open(response, crypto, key)
                    if (key != null) {
                        val reply = BleFrames.result(plain)
                        if (reply.source != command) continue
                        BleFrames.checkResult(reply.code)
                    }
                    result = plain
                }
                result
            }
        }

        private suspend fun writeCommand(command: Int, payload: ByteArray, key: ByteArray?) {
            val packet = BleFrames.seal(sequence.next(), command, payload, crypto, key)
            for (chunk in BleFrames.chunks(packet, mtu, sequence::next)) {
                if (!write(checkNotNull(connection), chunk)) throw ProtocolException("GATT_WRITE", Problem.OFFLINE)
                val status = waitFor("GATT_WRITE_TIMEOUT") { writes.receive() }
                if (status != BluetoothGatt.GATT_SUCCESS) throw ProtocolException("GATT_WRITE_$status", Problem.OFFLINE)
            }
        }

        override fun close() {
            connection?.let { gatt ->
                runCatching { gatt.disconnect() }
                gatt.close()
            }
            connection = null
            fail("GATT_CLOSED")
        }

        private fun discover(gatt: BluetoothGatt) {
            if (!gatt.discoverServices()) fail("GATT_DISCOVER")
        }

        private fun fail(code: String) {
            val error = ProtocolException(code, Problem.OFFLINE)
            services.completeExceptionally(error)
            descriptorWritten.completeExceptionally(error)
            writes.close(error)
            notifications.close(error)
        }

        @Suppress("DEPRECATION")
        private fun subscribe(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor): Boolean {
            val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            return if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeDescriptor(descriptor, enable) == BluetoothStatusCodes.SUCCESS
            } else {
                descriptor.value = enable
                gatt.writeDescriptor(descriptor)
            }
        }

        @Suppress("DEPRECATION")
        private fun write(gatt: BluetoothGatt, value: ByteArray): Boolean {
            val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            return if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeCharacteristic(writer, value, type) == BluetoothStatusCodes.SUCCESS
            } else {
                writer.writeType = type
                writer.value = value
                gatt.writeCharacteristic(writer)
            }
        }

        private suspend fun <T : Any> waitFor(code: String, operation: suspend () -> T): T = withTimeoutOrNull(15_000) { operation() } ?: throw ProtocolException(code, Problem.OFFLINE)
    }

    companion object {
        private val SERVICE = UUID.fromString(BleCommands.SERVICE)
        private val WRITE = UUID.fromString(BleCommands.WRITE)
        private val NOTIFY = UUID.fromString(BleCommands.NOTIFY)
        private val CCCD = UUID.fromString(BleCommands.CCCD)

        fun permissions(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }
}
