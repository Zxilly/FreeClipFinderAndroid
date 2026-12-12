package dev.zxilly.freeclipfinder.ui.bind

import dev.zxilly.freeclipfinder.ble.BindingStep
import dev.zxilly.freeclipfinder.ble.BondedAudioDevice
import dev.zxilly.freeclipfinder.ble.Earbud
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.UiState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BindingGuidanceTest {
    @Test fun limitStartsAtAndroid14() {
        assertFalse(hasBindingLimit(33))
        assertTrue(hasBindingLimit(34))
        assertTrue(hasBindingLimit(36))
    }

    @Test fun transferAdviceOnlyAppliesToBluetoothFailuresBeforeCloudCommit() {
        for (step in listOf(BindingStep.C0, BindingStep.REGISTER)) {
            for (code in listOf("BLE_MTU", "BLE_REPLY_TIMEOUT", "GATT_WRITE", "GATT_WRITE_TIMEOUT", "GATT_WRITE_13")) {
                assertTrue(isBindingTransferFailure(step, code))
            }
            for (code in listOf("GATT_WRITE_CHARACTERISTIC", "TOKEN_REQUIRED", "PERMISSION_REQUIRED", "IO", "GATT_CONNECT_TIMEOUT")) {
                assertFalse(isBindingTransferFailure(step, code))
            }
        }
        assertFalse(isBindingTransferFailure(BindingStep.CONNECT, "BLE_REPLY_TIMEOUT"))
        assertFalse(isBindingTransferFailure(BindingStep.KEY_ROLL, "GATT_WRITE_TIMEOUT"))
    }

    @Test fun offerPairingOnlyWhenItHelpsDiscovery() {
        val searching = BindUi(scan = UiState.Loading)
        val others = searching.copy(scan = UiState.Data(Unit), earbuds = listOf(Earbud("a", "HUAWEI", -50)))
        val found = others.copy(earbuds = listOf(Earbud("b", "FreeClip 2", -40)))
        val paired = BindUi(bonded = listOf(BondedAudioDevice("b", "HUAWEI FreeClip 2")))
        val failed = UiState.Error(ProtocolException("SPP_CONNECT_TIMEOUT", Problem.OFFLINE))
        assertTrue(BindUi().offerPairingHelp())
        assertFalse(searching.offerPairingHelp())
        assertTrue(others.offerPairingHelp())
        assertFalse(found.offerPairingHelp())
        assertFalse(paired.offerPairingHelp())
        assertTrue(paired.copy(scan = UiState.Data(Unit)).offerPairingHelp())
        assertTrue(paired.copy(sppStatus = failed).offerPairingHelp())
        assertFalse(others.copy(sppStatus = UiState.Loading).offerPairingHelp())
    }
}
