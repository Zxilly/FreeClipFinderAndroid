package dev.zxilly.freeclipfinder.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
                    name.contains("HUAWEI", ignoreCase = true)
            }
            .map { BondedAudioDevice(it.address, it.name ?: it.address) }
            .sortedBy { it.name }
    }

    suspend fun inspectOfflineFind(btMac: String, name: String, enableSwitchIfOff: Boolean = false): OfflineFindSnapshot = lock.withLock {
        withContext(Dispatchers.IO) {
            val device = adapter().getRemoteDevice(btMac)
            val socket = openSocket(device)
            socket.use { link ->
                val decoder = MbbStreamDecoder()
                val infoPayload = exchange(link, decoder, MbbFrames.getOfflineInfoCommand(), MbbFrames.SUBCMD_GET_INFO)
                val info = MbbFrames.parseOfflineFindInfo(infoPayload)
                Log.i(
                    TAG,
                    "offlineInfo mac=${info.findNetworkMac} ready=${info.readyStatus} mode=${info.workingMode} " +
                        "act=(L=${info.leftActivated},R=${info.rightActivated},B=${info.boxActivated}) " +
                        "conn=(L=${info.leftConnected},R=${info.rightConnected}) " +
                        "fids=(L=${info.leftFid.isNotEmpty()},R=${info.rightFid.isNotEmpty()},B=${info.boxFid.isNotEmpty()}) " +
                        "uids=(L=${info.leftUid.isNotEmpty()},R=${info.rightUid.isNotEmpty()},B=${info.boxUid.isNotEmpty()}) " +
                        "boxVer=${info.boxVersion}"
                )
                var switchState = runCatching {
                    val swPayload = exchange(link, decoder, MbbFrames.getOfflineSwitchCommand(), MbbFrames.SUBCMD_GET_SWITCH)
                    MbbFrames.parseOfflineFindSwitch(swPayload)
                }.getOrNull()
                Log.i(TAG, "offlineSwitch=$switchState")
                if (enableSwitchIfOff && switchState != null && !switchState.anyEnabled) {
                    runCatching {
                        link.outputStream.write(MbbFrames.encode(MbbFrames.setOfflineSwitchCommand(true)))
                        link.outputStream.flush()
                        val updated = exchange(link, decoder, MbbFrames.getOfflineSwitchCommand(), MbbFrames.SUBCMD_GET_SWITCH)
                        switchState = MbbFrames.parseOfflineFindSwitch(updated)
                        Log.i(TAG, "offlineSwitch after enable=$switchState")
                    }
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
                link.outputStream.write(MbbFrames.encode(MbbFrames.setOfflineSwitchCommand(enabled)))
                link.outputStream.flush()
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

    private suspend fun exchange(
        socket: BluetoothSocket,
        decoder: MbbStreamDecoder,
        command: ByteArray,
        expectedSubcmd: Int
    ): ByteArray = coroutineScope {
        val frame = MbbFrames.encode(command)
        Log.i(TAG, "spp write ${frame.size}B subcmd=$expectedSubcmd")
        socket.outputStream.write(frame)
        socket.outputStream.flush()
        val input = socket.inputStream
        val buf = ByteArray(1024)
        var timedOut = false
        val watchdog = launch {
            delay(5_000)
            timedOut = true
            runCatching { socket.close() }
        }
        try {
            while (true) {
                val read = input.read(buf)
                if (read <= 0) throw IOException("SPP EOF")
                for (payload in decoder.feed(buf.copyOf(read))) {
                    val sub = MbbFrames.subcommand(payload)
                    Log.i(
                        TAG,
                        "spp recv ${payload.size}B svc=${payload.getOrNull(0)?.toInt()?.and(0xFF)} " +
                            "cmd=${payload.getOrNull(1)?.toInt()?.and(0xFF)} sub=$sub"
                    )
                    if (sub == expectedSubcmd) return@coroutineScope payload
                }
            }
        } catch (error: IOException) {
            if (timedOut) throw ProtocolException("SPP_REPLY_TIMEOUT", Problem.OFFLINE)
            throw ProtocolException("SPP_IO", Problem.OFFLINE, error.message)
        } finally {
            watchdog.cancel()
        }
        @Suppress("UNREACHABLE_CODE")
        throw ProtocolException("SPP_REPLY_TIMEOUT", Problem.OFFLINE)
    }

    private fun openSocket(device: BluetoothDevice): BluetoothSocket {
        val uuids = listOf(SPP_UUID, HUAWEI_SPP_UUID)
        var lastError: Exception? = null
        for (uuid in uuids) {
            for (insecure in listOf(false, true)) {
                val candidate = runCatching {
                    if (insecure) {
                        device.createInsecureRfcommSocketToServiceRecord(uuid)
                    } else {
                        device.createRfcommSocketToServiceRecord(uuid)
                    }
                }.getOrNull() ?: continue
                try {
                    candidate.connect()
                    Log.i(TAG, "spp connected uuid=$uuid insecure=$insecure")
                    return candidate
                } catch (error: Exception) {
                    runCatching { candidate.close() }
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
