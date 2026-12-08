package com.example.freeclipfinder.ble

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
import com.example.freeclipfinder.R
import com.example.freeclipfinder.data.PairingKey
import com.example.freeclipfinder.protocol.*
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class BindingStep { CONNECT, C0, REGISTER, COMPLETE }

sealed interface BindingState {
  data object Idle : BindingState
  data class Running(val step: BindingStep) : BindingState
  data class Failed(val step: BindingStep, val error: Exception) : BindingState
}

@Singleton
class BindingController @Inject constructor(
  @param:ApplicationContext private val context: Context,
  private val gatt: GattClient,
) {
  private val mutableState = MutableStateFlow<BindingState>(BindingState.Idle)
  val state = mutableState.asStateFlow()

  fun start(address: String) {
    if (mutableState.value is BindingState.Running) return
    mutableState.value = BindingState.Running(BindingStep.CONNECT)
    try {
      ContextCompat.startForegroundService(context, Intent(context, BindingService::class.java).putExtra(ADDRESS, address))
    } catch (error: Exception) {
      fail(error)
    }
  }

  suspend fun pair(address: String) {
    try {
      gatt.use(address) {
        mutableState.value = BindingState.Running(BindingStep.C0)
        // SPEC §7 does not define the connectAuth payload carrying ephY or the C0 command/offsets.
        // Stop before sending an undocumented command or writing any cloud pairing state.
        throw ProtocolException("PAIRING_WIRE_UNSPECIFIED", Problem.FORMAT, "§7 C0/C2/C3/C4C5")
      }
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
    val crypto = PairingCrypto()
    val period = PairingCrypto.period(System.currentTimeMillis(), key.bindTime)
    val longKey = crypto.longKey(key.mkTO, key.fid, key.n, key.r, period)
    try {
      val request = if (stop) BleCommands.STOP_SOUND else BleCommands.START_SOUND
      val tlvs = BleFrames.encodeTlvs(listOf(Tlv(BleCommands.REQUEST_TLV, byteArrayOf(request.toByte()))))
      val payload = crypto.gcm(longKey, tlvs, null)
      gatt.use(key.mac) { link ->
        val response = link.exchange(BleCommands.CMD_COMMON_REPLY, payload, encrypted = true)
        BleFrames.success(crypto.openGcm(longKey, response, null))
      }
    } finally {
      longKey.fill(0)
    }
  }

  companion object { const val ADDRESS = "address" }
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
      ServiceCompat.startForeground(this, 1, notification,
        if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
      if (address == null) {
        stopSelf(startId)
      } else {
        operation = scope.launch {
          try {
            controller.pair(address)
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

  companion object { private const val CHANNEL = "pairing" }
}
