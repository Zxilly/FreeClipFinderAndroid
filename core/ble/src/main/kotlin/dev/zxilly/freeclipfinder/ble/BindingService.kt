package dev.zxilly.freeclipfinder.ble

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.zxilly.freeclipfinder.ble.R
import dev.zxilly.freeclipfinder.model.PairingKey
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.protocol.BleCommands
import dev.zxilly.freeclipfinder.protocol.BleFrames
import dev.zxilly.freeclipfinder.protocol.PairingCrypto
import dev.zxilly.freeclipfinder.protocol.PairingGateway
import dev.zxilly.freeclipfinder.protocol.PairingStage
import dev.zxilly.freeclipfinder.protocol.Tlv
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class BindingStep { CONNECT, C0, REGISTER, KEY_ROLL, COMPLETE }

sealed interface BindingState {
    data object Idle : BindingState
    data class Running(val step: BindingStep) : BindingState
    data class Failed(val step: BindingStep, val error: Exception) : BindingState
    data class Complete(val name: String) : BindingState
}

@Singleton
class BindingController @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val gatt: GattClient,
    private val repository: PairingGateway
) {
    private val mutableState = MutableStateFlow<BindingState>(BindingState.Idle)
    val state = mutableState.asStateFlow()
    private val soundLock = Mutex()
    private val soundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeSound: SoundSession? = null

    private class SoundSession(val link: GattClient.Link, val ltk: ByteArray, val timeoutJob: Job) {
        fun close() {
            timeoutJob.cancel()
            runCatching { link.close() }
            ltk.fill(0)
        }
    }

    fun start(earbud: Earbud) {
        if (mutableState.value is BindingState.Running) return
        mutableState.value = BindingState.Running(BindingStep.CONNECT)
        try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, BindingService::class.java).putExtra(ADDRESS, earbud.address).putExtra(NAME, earbud.name)
            )
        } catch (error: Exception) {
            fail(error)
        }
    }

    fun cancel() {
        if (mutableState.value is BindingState.Running) context.stopService(Intent(context, BindingService::class.java))
    }

    suspend fun pair(address: String, name: String) {
        try {
            val records = gatt.use(address) { link ->
                repository.pair(link, address, name) { step ->
                    mutableState.value = BindingState.Running(
                        when (step) {
                            PairingStage.C0 -> BindingStep.C0
                            PairingStage.REGISTER -> BindingStep.REGISTER
                            PairingStage.KEY_ROLL -> BindingStep.KEY_ROLL
                        }
                    )
                }
            }
            mutableState.value = BindingState.Complete(records.first().displayName)
        } catch (cancelled: CancellationException) {
            mutableState.value = BindingState.Idle
            throw cancelled
        } catch (error: Exception) {
            fail(error)
        }
    }

    fun fail(error: Exception) {
        val step = (mutableState.value as? BindingState.Running)?.step ?: BindingStep.CONNECT
        mutableState.value = BindingState.Failed(step, error)
    }

    suspend fun sound(keys: List<PairingKey>, stop: Boolean) = soundLock.withLock {
        if (stop) {
            val current = activeSound
            activeSound = null
            if (current != null) {
                try {
                    val payload = BleFrames.encodeTlvs(listOf(Tlv(BleCommands.REQUEST_TLV, byteArrayOf(BleCommands.STOP_SOUND.toByte()))))
                    withContext(Dispatchers.IO) {
                        current.link.exchange(BleCommands.STOP_SOUND, payload, current.ltk)
                    }
                    return@withLock
                } catch (_: Exception) {
                    // Fall back to fresh connection if the long-lived link already dropped.
                } finally {
                    current.close()
                }
            }
            command(keys, BleCommands.STOP_SOUND, keepAlive = false)
        } else {
            activeSound?.close()
            activeSound = null
            val session = command(keys, BleCommands.START_SOUND, keepAlive = true)
            if (session != null) {
                activeSound = session
            }
        }
    }

    suspend fun unpairNearby(key: PairingKey) {
        soundLock.withLock {
            activeSound?.close()
            activeSound = null
        }
        awaitNearbyUnpair { command(listOf(key), BleCommands.UNPAIR, keepAlive = false) }
    }

    private suspend fun command(keys: List<PairingKey>, command: Int, keepAlive: Boolean): SoundSession? = withContext(Dispatchers.IO) {
        val crypto = PairingCrypto()
        val now = System.currentTimeMillis()
        val targets = LinkedHashMap<String, Pair<PairingKey, ByteArray>>()
        val fallback = mutableListOf<Pair<String, ByteArray>>()
        try {
            for (key in keys) {
                val currentPeriod = PairingCrypto.period(now, key.pairingTime)
                val basePublic = key.keyP
                val startP = (currentPeriod - 8).coerceAtLeast(1)
                val endP = currentPeriod + 2
                val periods = buildList {
                    add(currentPeriod)
                    if (1 !in startP..endP) add(1)
                    for (p in endP downTo startP) if (p != currentPeriod) add(p)
                }
                if (basePublic != null && basePublic.size == PairingCrypto.PUBLIC_KEY_224) {
                    for (p in periods) {
                        val roll = crypto.shortPeriodRoll(basePublic, key.mkTO, key.fid, key.n, key.r, p)
                        val mac = PairingCrypto.rotatedMac(roll.publicKeyPrefix)
                        val ltk = roll.longKey.copyOf()
                        roll.clear()
                        targets.putIfAbsent(mac.uppercase(), key to ltk)
                        if (p == currentPeriod && key.fid == key.sn) {
                            fallback += mac to ltk.copyOf()
                        }
                    }
                    // Also include daily long-period MACs (used when accessory enters offline/long-period beacon).
                    val currentLtk = crypto.longKey(key.mkTO, key.fid, key.n, key.r, currentPeriod)
                    val derived = crypto.deriveOfflineKeys(basePublic, ByteArray(PairingCrypto.PRIVATE_KEY_224) { 1 }, key.mkTO, key.fid, key.n, key.r, key.pairingTime, now)
                    for (d in derived) {
                        val mac = PairingCrypto.rotatedMac(hexToBytes(d.firstSixByte))
                        targets.putIfAbsent(mac.uppercase(), key to currentLtk.copyOf())
                    }
                    currentLtk.fill(0)
                }
                if (key.mac.isNotBlank()) {
                    val ltk = crypto.longKey(key.mkTO, key.fid, key.n, key.r, currentPeriod)
                    targets.putIfAbsent(key.mac.uppercase(), key to ltk)
                    if (key.fid == key.sn) fallback += key.mac to ltk.copyOf()
                }
            }

            // Scan BLE briefly (matching FastScanManager) to locate the accessory's active rotated MAC.
            val matchedSeen = withTimeoutOrNull(4_500) {
                gatt.scan().firstOrNull { seen -> targets.containsKey(seen.address.uppercase()) }
            }
            val matched = matchedSeen?.let { seen ->
                val hit = targets.getValue(seen.address.uppercase())
                android.util.Log.i("FinderGatt", "ring scan matched live mac=${seen.address} rssi=${seen.rssi}")
                seen.address to hit.second
            } ?: run {
                android.util.Log.w("FinderGatt", "ring scan missed; targets=${targets.keys.take(12).joinToString()}")
                null
            }

            val ordered = buildList {
                matched?.let { add(it) }
                for (item in fallback) {
                    if (none { it.first.equals(item.first, ignoreCase = true) }) add(item)
                }
            }
            val payload = BleFrames.encodeTlvs(listOf(Tlv(BleCommands.REQUEST_TLV, byteArrayOf(command.toByte()))))
            var lastError: ProtocolException? = null
            for ((address, primaryLtk) in ordered) {
                val matchedKey = targets[address.uppercase()]?.first ?: keys.first()
                val currentPeriod = PairingCrypto.period(now, matchedKey.pairingTime)
                val extraPeriods = listOf(currentPeriod, currentPeriod - 1, currentPeriod + 1, 1)
                    .filter { it >= 1 }
                    .distinct()
                val ltkCandidates = buildList {
                    add(primaryLtk.copyOf())
                    for (p in extraPeriods) {
                        val candidate = crypto.longKey(matchedKey.mkTO, matchedKey.fid, matchedKey.n, matchedKey.r, p)
                        if (none { it.contentEquals(candidate) }) add(candidate) else candidate.fill(0)
                    }
                }
                var link: GattClient.Link? = null
                var kept = false
                try {
                    android.util.Log.i("FinderGatt", "ring connecting mac=$address cmd=0x${command.toString(16)} ltks=${ltkCandidates.size}")
                    link = gatt.open(address, maxAttempts = 1)
                    var decryptFail: ProtocolException? = null
                    var workingLtk: ByteArray? = null
                    for (ltk in ltkCandidates) {
                        try {
                            link.exchange(command, payload, ltk)
                            workingLtk = ltk.copyOf()
                            break
                        } catch (error: ProtocolException) {
                            // 0x9f = CommandUtil.ERROR_TAG_DECRYPTION (period LTK drift); try adjacent period LTK on same link.
                            if (error.code == "0x9f") {
                                decryptFail = error
                            } else {
                                throw error
                            }
                        }
                    }
                    val okLtk = workingLtk ?: throw checkNotNull(decryptFail)
                    if (keepAlive) {
                        val heldLink = link
                        val timeoutJob = soundScope.launch {
                            delay(120_000)
                            soundLock.withLock {
                                if (activeSound?.link === heldLink) {
                                    activeSound?.close()
                                    activeSound = null
                                }
                            }
                        }
                        kept = true
                        return@withContext SoundSession(heldLink, okLtk, timeoutJob)
                    } else {
                        okLtk.fill(0)
                        return@withContext null
                    }
                } catch (error: ProtocolException) {
                    if (error.problem != Problem.OFFLINE && error.code != "0x9f") throw error
                    lastError = error
                } finally {
                    if (!kept) runCatching { link?.close() }
                    ltkCandidates.forEach { it.fill(0) }
                }
            }
            throw lastError ?: ProtocolException("GATT_CONNECT", Problem.OFFLINE)
        } finally {
            targets.values.forEach { it.second.fill(0) }
            fallback.forEach { it.second.fill(0) }
        }
    }

    private fun hexToBytes(hex: String): ByteArray = ByteArray(hex.length / 2) { i ->
        hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }

    companion object {
        const val ADDRESS = "address"
        const val NAME = "name"
    }
}

// A successful non-keepalive command has no live session to return. Use Unit
// for completion so that only expiry of this timeout produces null.
internal suspend fun awaitNearbyUnpair(command: suspend () -> Unit) {
    withTimeoutOrNull(8_000) { command() } ?: throw ProtocolException("BLE_TIMEOUT", Problem.OFFLINE)
}

@AndroidEntryPoint
class BindingService : Service() {
    @Inject lateinit var controller: BindingController
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var operation: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (operation?.isActive == true) return START_NOT_STICKY
        val address = intent?.getStringExtra(BindingController.ADDRESS)
        val name = intent?.getStringExtra(BindingController.NAME).orEmpty()
        try {
            val manager = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.bind_title), NotificationManager.IMPORTANCE_LOW))
            }
            val notification = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(getString(R.string.bind_title))
                .setContentText(getString(R.string.bind_connect))
                .setOngoing(true)
                .build()
            ServiceCompat.startForeground(
                this,
                1,
                notification,
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
            )
            if (address == null) {
                stopSelf(startId)
            } else {
                operation = scope.launch {
                    try {
                        controller.pair(address, name)
                    } finally {
                        stopSelf(startId)
                    }
                }
            }
        } catch (error: Exception) {
            controller.fail(error)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "pairing"
    }
}
