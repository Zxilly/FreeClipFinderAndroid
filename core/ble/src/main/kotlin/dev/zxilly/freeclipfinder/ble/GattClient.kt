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
import android.os.ParcelUuid
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.protocol.BleCommands
import dev.zxilly.freeclipfinder.protocol.BleFrameAssembler
import dev.zxilly.freeclipfinder.protocol.BleFrames
import dev.zxilly.freeclipfinder.protocol.PairingCrypto
import dev.zxilly.freeclipfinder.protocol.PairingLink
import java.io.Closeable
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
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
            val serviceUuids = record?.serviceUuids.orEmpty()
            val serviceData = record?.serviceData.orEmpty()
            val hasFindService = serviceUuids.any { it.uuid == SERVICE || it in HUAWEI_ADV_UUIDS } ||
                serviceData.keys.any { it in HUAWEI_ADV_UUIDS }
            val huaweiManuf = record?.getManufacturerSpecificData(HUAWEI_COMPANY_ID)
            val isHuaweiFind = hasFindService || (huaweiManuf != null && huaweiManuf.isNotEmpty() && isConnectable(result))
            val matchesName = name?.let {
                it.contains("FreeClip", ignoreCase = true) ||
                    it.contains("FreeBuds", ignoreCase = true) ||
                    it.contains("HUAWEI", ignoreCase = true)
            } == true
            if (isHuaweiFind || matchesName) {
                val label = name?.takeIf { it.isNotBlank() } ?: "HUAWEI Find (${result.device.address.takeLast(5)})"
                android.util.Log.i(
                    "FinderGatt",
                    "scan hit addr=${result.device.address} rssi=${result.rssi} name=$name " +
                        "uuids=${serviceUuids.size} svcData=${serviceData.keys.joinToString()} manufLen=${huaweiManuf?.size ?: 0}"
                )
                trySend(Earbud(result.device.address, label, result.rssi))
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

    suspend fun open(address: String, maxAttempts: Int = 3): Link = connections.withLock {
        val device = adapter().getRemoteDevice(address)
        // Fresh advertisements are short-lived: retry ONLY GATT connection failures
        // before running the protocol block so cloud/protocol errors are never retried.
        var last: ProtocolException = ProtocolException("GATT_CONNECT", Problem.OFFLINE)
        var connected: Link? = null
        for (attempt in 0 until maxAttempts.coerceAtLeast(1)) {
            val candidate = Link()
            try {
                candidate.connect(context, device)
                connected = candidate
                break
            } catch (error: ProtocolException) {
                candidate.close()
                last = error
                android.util.Log.w("FinderGatt", "connect attempt ${attempt + 1} to $address failed: ${error.code}")
                if (error.problem != Problem.OFFLINE) throw error
            } catch (error: Exception) {
                candidate.close()
                throw error
            }
        }
        connected ?: throw last
    }

    suspend fun <T> use(address: String, maxAttempts: Int = 3, block: suspend (Link) -> T): T = open(address, maxAttempts).use { link -> block(link) }

    private fun adapter(): BluetoothAdapter {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) throw ProtocolException("BLE_DISABLED", Problem.OFFLINE)
        return adapter
    }

    class Link :
        Closeable,
        PairingLink {
        private val crypto = PairingCrypto()
        private var connection: BluetoothGatt? = null
        private lateinit var writer: BluetoothGattCharacteristic
        private val services = CompletableDeferred<BluetoothGattService>()
        private val descriptorWritten = CompletableDeferred<Int>()
        private val mtuReady = CompletableDeferred<Int>()
        private val writes = Channel<Int>(Channel.BUFFERED)
        private val notifications = Channel<ByteArray>(Channel.BUFFERED)

        @Volatile private var mtu = 23

        private val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                android.util.Log.i("FinderGatt", "state status=$status newState=$newState")
                if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    fail("GATT_CONNECTION_$status")
                } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                    // Match BleConnectImpl.onConnectionStateChange -> onMtuChanged -> discoverServices:
                    // Android GATT serializes ATT operations, so calling discoverServices() and
                    // requestMtu(211) back-to-back causes requestMtu(211) to be dropped.
                    // On Android 14+ (API 34+), calling requestMtu(211) is forced by AOSP to 517,
                    // so skip requestMtu there and discover immediately.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        if (!gatt.requestMtu(211)) {
                            mtuReady.complete(mtu)
                            discover(gatt)
                        }
                    } else {
                        mtuReady.complete(mtu)
                        discover(gatt)
                    }
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                android.util.Log.i("FinderGatt", "mtu status=$status mtu=$mtu")
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    this@Link.mtu = mtu
                }
                if (mtuReady.complete(this@Link.mtu)) {
                    discover(gatt)
                }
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
                if (characteristic.uuid == NOTIFY) {
                    if (notifications.trySend(value.copyOf()).isFailure) fail("BLE_NOTIFY_QUEUE")
                }
            }

            @Deprecated("BluetoothGatt callback for API 24–32")
            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                onCharacteristicChanged(gatt, characteristic, characteristic.value ?: return)
            }
        }

        @Suppress("DEPRECATION")
        @RequiresApi(Build.VERSION_CODES.O)
        private fun connectLe(gatt: BluetoothDevice, context: Context) {
            // Dual-mode audio peripherals that are already system-paired get
            // routed over BR/EDR by some stacks even with TRANSPORT_LE; the
            // explicit preferred PHY keeps the link on LE.
            connection = gatt.connectGatt(
                context,
                false,
                callback,
                BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M
            ) ?: throw ProtocolException("GATT_CONNECT", Problem.OFFLINE)
        }

        @Suppress("DEPRECATION")
        private fun connectCompatible(gatt: BluetoothDevice, context: Context) {
            connection = gatt.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: throw ProtocolException("GATT_CONNECT", Problem.OFFLINE)
        }

        suspend fun connect(context: Context, device: BluetoothDevice) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                connectLe(device, context)
            } else {
                connectCompatible(device, context)
            }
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
            withTimeoutOrNull(2_000) { mtuReady.await() }
            // Match BleConnectManager.onDescriptorWrite + CommandListener.onBleReady:
            // request high-power (7.5–15ms CI) connection parameters and let LL update settle
            // so multi-packet writes (e.g. 60-packet 0x11 at mtu=23) finish well under MCU RX timeout.
            val prioOk = gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            delay(200)
            android.util.Log.i("FinderGatt", "ready mtu=$mtu prioHigh=$prioOk writerProps=0x${writer.properties.toString(16)}")
        }

        override suspend fun send(command: Int, payload: ByteArray, key: ByteArray) {
            writeCommand(command, payload, key)
        }

        override suspend fun write(command: Int, payload: ByteArray) {
            writeCommand(command, payload, null)
        }

        override suspend fun exchange(command: Int, payload: ByteArray, key: ByteArray?): ByteArray {
            android.util.Log.i("FinderGatt", "exchange cmd=0x" + command.toString(16) + " payload=" + payload.size + "B")
            writeCommand(command, payload, key)
            val expected = if (key == null) command else BleCommands.RECEIVE_RESULT
            return waitFor("BLE_REPLY_TIMEOUT") {
                val assembler = BleFrameAssembler()
                var result: ByteArray? = null
                while (result == null) {
                    val response = assembler.accept(notifications.receive()) ?: continue
                    android.util.Log.i(
                        "FinderGatt",
                        "frame cmd=0x" + response.command.toString(16) + " flags=" + response.flags + " size=" + response.payload.size
                    )
                    if (response.command != expected) continue
                    // Per CommandUtil.compactTLVPayload + config.json, 0x1D (CMD_COMMON_REPLY)
                    // carries flags=0 (plain TLV 2D 02 <srcCmd> <resultCode>) even in reply to encrypted commands.
                    val responseKey = if (response.command == BleCommands.RECEIVE_RESULT && response.flags == BleFrames.PLAIN) null else key
                    val plain = BleFrames.open(response, crypto, responseKey)
                    if (key != null) {
                        val reply = BleFrames.result(plain)
                        android.util.Log.i("FinderGatt", "0x1d reply src=0x${reply.source.toString(16)} code=0x${reply.code.toString(16)}")
                        if (reply.source != command) continue
                        BleFrames.checkResult(reply.code)
                    }
                    result = plain
                }
                result
            }
        }

        private suspend fun writeCommand(command: Int, payload: ByteArray, key: ByteArray?) {
            val wirePayload = if (command == BleCommands.CONFIGURATION_FINAL && key == null && mtu < 211) {
                val chunkLimit = minOf(minOf(mtu - 3, 512) - BleFrames.HEADER_SIZE, BleFrames.ENCRYPTED_CHUNK)
                val tlvMax = minOf((chunkLimit - 2).coerceAtLeast(1), BleFrames.TLV_MAX)
                val tlvs = BleFrames.decodeTlvs(payload)
                val out = java.io.ByteArrayOutputStream()
                for (tlv in tlvs) {
                    var offset = 0
                    while (offset < tlv.value.size) {
                        val len = minOf(tlv.value.size - offset, tlvMax)
                        out.write(tlv.type and 0xFF)
                        out.write(len and 0xFF)
                        out.write(tlv.value, offset, len)
                        offset += len
                    }
                }
                out.toByteArray()
            } else {
                payload
            }
            val packet = BleFrames.seal(command, wirePayload, crypto, key)
            val chunks = BleFrames.chunks(packet, mtu)
            val reliableAck = (writer.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
            for ((index, chunk) in chunks.withIndex()) {
                if (!write(checkNotNull(connection), chunk, reliableAck)) throw ProtocolException("GATT_WRITE", Problem.OFFLINE)
                val status = waitFor("GATT_WRITE_TIMEOUT") { writes.receive() }
                if (status != BluetoothGatt.GATT_SUCCESS) throw ProtocolException("GATT_WRITE_$status", Problem.OFFLINE)
                if (!reliableAck && index < chunks.lastIndex) delay(8)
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
            mtuReady.completeExceptionally(error)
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
        private fun write(gatt: BluetoothGatt, value: ByteArray, reliableAck: Boolean): Boolean {
            // Prefer WRITE_TYPE_DEFAULT (ATT Write Request with per-packet ACK) when supported so
            // multi-package writes (e.g. 60-packet 0x11 at mtu=23) never overrun the MCU RX FIFO.
            val type = if (reliableAck) {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            }
            return if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeCharacteristic(writer, value, type) == BluetoothStatusCodes.SUCCESS
            } else {
                writer.writeType = type
                writer.value = value
                gatt.writeCharacteristic(writer)
            }
        }

        private suspend fun <T : Any> waitFor(code: String, operation: suspend () -> T): T = withTimeoutOrNull(25_000) { operation() } ?: throw ProtocolException(code, Problem.OFFLINE)
    }

    companion object {
        private val SERVICE = UUID.fromString(BleCommands.SERVICE)
        private val WRITE = UUID.fromString(BleCommands.WRITE)
        private val NOTIFY = UUID.fromString(BleCommands.NOTIFY)
        private val CCCD = UUID.fromString(BleCommands.CCCD)
        private const val HUAWEI_COMPANY_ID = 0x027D
        private val HUAWEI_ADV_UUIDS = setOf(
            ParcelUuid.fromString("0000fdee-0000-1000-8000-00805f9b34fb"),
            ParcelUuid.fromString("0000fd44-0000-1000-8000-00805f9b34fb"),
            ParcelUuid.fromString("0000fd9a-0000-1000-8000-00805f9b34fb")
        )

        private fun isConnectable(result: ScanResult): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            result.isConnectable
        } else {
            true
        }

        fun permissions(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }
}
