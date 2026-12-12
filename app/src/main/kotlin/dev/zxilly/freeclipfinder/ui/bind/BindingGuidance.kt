package dev.zxilly.freeclipfinder.ui.bind

import android.os.Build
import dev.zxilly.freeclipfinder.ble.BindingStep
import dev.zxilly.freeclipfinder.model.UiState

internal fun hasBindingLimit(sdk: Int) = sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

// The cloud may already have committed the binding by the time key rotation starts.
internal fun isBindingTransferFailure(step: BindingStep, code: String): Boolean {
    if (step != BindingStep.C0 && step != BindingStep.REGISTER) return false
    return when (code) {
        "BLE_MTU", "BLE_REPLY_TIMEOUT", "GATT_WRITE", "GATT_WRITE_TIMEOUT" -> true
        else -> code.startsWith("GATT_WRITE_") && code.removePrefix("GATT_WRITE_").toIntOrNull() != null
    }
}

internal fun BindUi.offerPairingHelp(): Boolean {
    if (scan is UiState.Loading || scan is UiState.Error || sppStatus is UiState.Loading) return false
    if (snapshot != null || earbuds.any { it.namedFreeClip }) return false
    // A scan can return unrelated Huawei devices. A Bluetooth bond alone does not mean connected.
    return scan is UiState.Data || sppStatus is UiState.Error || bonded.none { it.name.contains("FreeClip", ignoreCase = true) }
}
