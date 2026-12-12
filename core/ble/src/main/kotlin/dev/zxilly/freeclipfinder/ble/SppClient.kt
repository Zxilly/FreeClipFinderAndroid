package dev.zxilly.freeclipfinder.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.protocol.MbbFrames
import dev.zxilly.freeclipfinder.protocol.MbbStreamDecoder
import dev.zxilly.freeclipfinder.protocol.OfflineFindInfo
import dev.zxilly.freeclipfinder.protocol.OfflineFindSwitchState
import dev.zxilly.freeclipfinder.protocol.OfflineFindUrl
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class BondedAudioDevice(val address: String, val name: String)

data class OfflineFindSnapshot(
    val btMac: String,
    val name: String,
    val info: OfflineFindInfo,
    val switchState: OfflineFindSwitchState?
)

/**
 * Classic Bluetooth SPP MBB (0x5A) client matching SmartAudio UUIDConfig (00001101-...)
 * and HarmonyOS AudioAccessoryManager OfflineFindMbb (SERVICE=43, CMD=175).
 */
@Singleton
@SuppressLint("MissingPermission")
class SppClient @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val lock = Mutex()

    fun bondedHuaweiAudio(): List<BondedAudioDevice> {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        return adapter.bondedDevices.orEmpty()
            .filter { device ->
                val name = device.name.orEmpty()
                name.contains("FreeClip", ignoreCase = true) ||
                    name.contains("FreeBuds", ignoreCase = true) ||
                    (name.contains("HUAWEI", ignoreCase = true) && device.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO)
            }
            .map { BondedAudioDevice(it.address, it.name ?: it.address) }
            .sortedWith(compareByDescending<BondedAudioDevice> { it.name.contains("FreeClip", ignoreCase = true) }.thenBy { it.name })
    }

    suspend fun inspectOfflineFind(btMac: String, name: String, enableSwitchIfOff: Boolean = false): OfflineFindSnapshot = lock.withLock {
        withContext(Dispatchers.IO) {
            val device = adapter().getRemoteDevice(btMac)
            val socket = openSocket(device)
            socket.use { link ->
                val decoder = MbbStreamDecoder()
                val infoPayload = exchange(link, decoder, MbbFrames.getOfflineInfoCommand(), MbbFrames.SUBCMD_GET_INFO)
                val info = MbbFrames.parseOfflineFindInfo(infoPayload)
                var switchState = try {
                    val swPayload = exchange(link, decoder, MbbFrames.getOfflineSwitchCommand(), MbbFrames.SUBCMD_GET_SWITCH)
                    MbbFrames.parseOfflineFindSwitch(swPayload)
                } catch (error: Exception) {
                    if (error is CancellationException || enableSwitchIfOff) throw error
                    null // Some firmware versions only support the status query.
                }
                if (enableSwitchIfOff && switchState != null && !switchState.anyEnabled) {
                    writeSwitch(link, true)
                    val updated = exchange(link, decoder, MbbFrames.getOfflineSwitchCommand(), MbbFrames.SUBCMD_GET_SWITCH)
                    switchState = MbbFrames.parseOfflineFindSwitch(updated)
                }
                OfflineFindSnapshot(btMac, name, info, switchState)
            }
        }
    }

    suspend fun setOfflineSwitch(btMac: String, enabled: Boolean): OfflineFindSwitchState? = lock.withLock {
        withContext(Dispatchers.IO) {
            val device = adapter().getRemoteDevice(btMac)
            openSocket(device).use { link ->
                val decoder = MbbStreamDecoder()
                writeSwitch(link, enabled)
                runCatching {
                    val payload = exchange(link, decoder, MbbFrames.getOfflineSwitchCommand(), MbbFrames.SUBCMD_GET_SWITCH)
                    MbbFrames.parseOfflineFindSwitch(payload)
                }.getOrNull()
            }
        }
    }

    suspend fun requestOfflineUrl(btMac: String, itemType: Int = MbbFrames.ITEM_BOX): OfflineFindUrl? = lock.withLock {
        withContext(Dispatchers.IO) {
            val device = adapter().getRemoteDevice(btMac)
            openSocket(device).use { link ->
                val decoder = MbbStreamDecoder()
                val payload = exchange(link, decoder, MbbFrames.getOfflineUrlCommand(itemType), MbbFrames.SUBCMD_GET_URL)
                MbbFrames.parseOfflineFindUrl(payload)
            }
        }
    }

    private suspend fun writeSwitch(socket: BluetoothSocket, enabled: Boolean) {
        socketOperation(socket, 5_000, "SPP_REPLY_TIMEOUT") {
            socket.outputStream.write(MbbFrames.encode(MbbFrames.setOfflineSwitchCommand(enabled)))
            socket.outputStream.flush()
        }
    }

    private suspend fun exchange(
        socket: BluetoothSocket,
        decoder: MbbStreamDecoder,
        command: ByteArray,
        expectedSubcmd: Int
    ): ByteArray = try {
        socketOperation(socket, 5_000, "SPP_REPLY_TIMEOUT") {
            socket.outputStream.write(MbbFrames.encode(command))
            socket.outputStream.flush()
            val input = socket.inputStream
            val buf = ByteArray(1024)
            var result: ByteArray? = null
            while (result == null) {
                val read = input.read(buf)
                if (read <= 0) throw IOException("SPP EOF")
                result = decoder.feed(buf.copyOf(read)).firstOrNull { MbbFrames.subcommand(it) == expectedSubcmd }
            }
            result
        }
    } catch (error: IOException) {
        throw ProtocolException("SPP_IO", Problem.OFFLINE)
    }

    private suspend fun openSocket(device: BluetoothDevice): BluetoothSocket {
        val uuids = listOf(SPP_UUID, HUAWEI_SPP_UUID)
        var lastError: Exception? = null
        for (uuid in uuids) {
            for (insecure in listOf(false, true)) {
                currentCoroutineContext().ensureActive()
                val candidate = runCatching {
                    if (insecure) {
                        device.createInsecureRfcommSocketToServiceRecord(uuid)
                    } else {
                        device.createRfcommSocketToServiceRecord(uuid)
                    }
                }.getOrNull() ?: continue
                try {
                    socketOperation(candidate, 4_000, "SPP_CONNECT_TIMEOUT") { candidate.connect() }
                    Log.i(TAG, "spp connected uuid=$uuid insecure=$insecure")
                    return candidate
                } catch (error: Exception) {
                    runCatching { candidate.close() }
                    if (error is CancellationException || error is SecurityException) throw error
                    lastError = error
                    Log.w(TAG, "spp connect failed uuid=$uuid insecure=$insecure: ${error.message}")
                }
            }
        }
        throw ProtocolException("SPP_CONNECT", Problem.OFFLINE, lastError?.message)
    }

    private fun adapter(): BluetoothAdapter {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) throw ProtocolException("BLE_DISABLED", Problem.OFFLINE)
        return adapter
    }

    companion object {
        private const val TAG = "FinderSpp"
        private val SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
        private val HUAWEI_SPP_UUID = UUID.fromString("0000fd9a-0000-1000-8000-00805f9b34fb")
    }
}
