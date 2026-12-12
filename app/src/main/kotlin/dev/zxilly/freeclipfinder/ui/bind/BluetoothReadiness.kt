package dev.zxilly.freeclipfinder.ui.bind

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.zxilly.freeclipfinder.ble.GattClient

internal enum class BluetoothReadiness { UNSUPPORTED, PERMISSION, OFF, LOCATION, READY }

@SuppressLint("MissingPermission")
internal fun bluetoothReadiness(context: Context): BluetoothReadiness {
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    if (adapter == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
        return BluetoothReadiness.UNSUPPORTED
    }
    if (GattClient.permissions().any { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }) {
        return BluetoothReadiness.PERMISSION
    }
    if (!adapter.isEnabled) return BluetoothReadiness.OFF
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        val location = context.getSystemService(LocationManager::class.java)
        if (location != null && !LocationManagerCompat.isLocationEnabled(location)) return BluetoothReadiness.LOCATION
    }
    return BluetoothReadiness.READY
}

@Composable
internal fun rememberBluetoothReadiness(model: BindViewModel): BluetoothReadiness {
    val context = LocalContext.current
    var status by remember(context) { mutableStateOf(bluetoothReadiness(context)) }
    LifecycleResumeEffect(model, context) {
        fun refresh() {
            status = bluetoothReadiness(context)
            if (status == BluetoothReadiness.READY) model.refreshBonded() else model.clearDiscovery()
        }

        val changes = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) addAction(LocationManager.MODE_CHANGED_ACTION)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // Only use state reported by the platform, never broadcast extras.
                refresh()
            }
        }
        ContextCompat.registerReceiver(context, receiver, changes, ContextCompat.RECEIVER_EXPORTED)
        refresh()
        onPauseOrDispose {
            context.unregisterReceiver(receiver)
            model.stopScan()
        }
    }
    return status
}
