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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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

    suspend fun sound(key: PairingKey, stop: Boolean) {
        command(key, if (stop) BleCommands.STOP_SOUND else BleCommands.START_SOUND)
    }

    suspend fun unpairNearby(key: PairingKey) {
        withTimeoutOrNull(8_000) { command(key, BleCommands.UNPAIR) }
            ?: throw ProtocolException("BLE_TIMEOUT", Problem.OFFLINE)
    }

    private suspend fun command(key: PairingKey, command: Int) = withContext(Dispatchers.IO) {
        gatt.use(key.mac) { link ->
            val period = PairingCrypto.period(System.currentTimeMillis(), key.pairingTime)
            val ltk = PairingCrypto().longKey(key.mkTO, key.fid, key.n, key.r, period)
            try {
                val payload = BleFrames.encodeTlvs(listOf(Tlv(BleCommands.REQUEST_TLV, byteArrayOf(command.toByte()))))
                link.exchange(command, payload, ltk)
            } finally {
                ltk.fill(0)
            }
        }
    }

    companion object {
        const val ADDRESS = "address"
        const val NAME = "name"
    }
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
