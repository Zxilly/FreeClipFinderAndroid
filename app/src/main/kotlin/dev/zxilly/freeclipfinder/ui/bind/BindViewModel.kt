package dev.zxilly.freeclipfinder.ui.bind

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.zxilly.freeclipfinder.ble.BindingController
import dev.zxilly.freeclipfinder.ble.BindingState
import dev.zxilly.freeclipfinder.ble.BondedAudioDevice
import dev.zxilly.freeclipfinder.ble.Earbud
import dev.zxilly.freeclipfinder.ble.GattClient
import dev.zxilly.freeclipfinder.ble.OfflineFindSnapshot
import dev.zxilly.freeclipfinder.ble.SppClient
import dev.zxilly.freeclipfinder.data.FinderSession
import dev.zxilly.freeclipfinder.model.UiState
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@HiltViewModel
class BindViewModel @Inject constructor(
    private val gatt: GattClient,
    private val spp: SppClient,
    private val binding: BindingController,
    private val session: FinderSession
) : ViewModel() {
    private val mutableUi = MutableStateFlow(BindUi())
    val ui = mutableUi.asStateFlow()
    private val dismissed = MutableStateFlow<BindingState?>(null)
    val bindingState = combine(binding.state, dismissed) { state, ignored ->
        if (state === ignored) BindingState.Idle else state
    }.stateIn(viewModelScope, SharingStarted.Eagerly, binding.state.value)

    fun dismissResult() {
        val state = binding.state.value
        if (state is BindingState.Complete || state is BindingState.Failed) dismissed.value = state
    }

    private var scanJob: Job? = null
    private var sppJob: Job? = null

    fun refreshBonded() {
        val devices = runCatching { spp.bondedHuaweiAudio() }.getOrDefault(emptyList())
        mutableUi.update { it.copy(bonded = devices) }
    }

    fun inspectBonded(device: BondedAudioDevice, enableSwitch: Boolean = false) {
        sppJob?.cancel()
        sppJob = viewModelScope.launch {
            session.perform({ state -> mutableUi.update { it.copy(sppStatus = state) } }) {
                val snapshot = spp.inspectOfflineFind(device.address, device.name, enableSwitchIfOff = enableSwitch)
                mutableUi.update { it.copy(snapshot = snapshot) }
            }
        }
    }

    fun enableOfflineSwitch(device: BondedAudioDevice) {
        sppJob?.cancel()
        sppJob = viewModelScope.launch {
            session.perform({ state -> mutableUi.update { it.copy(sppStatus = state) } }) {
                spp.setOfflineSwitch(device.address, enabled = true)
                val snapshot = spp.inspectOfflineFind(device.address, device.name, enableSwitchIfOff = false)
                mutableUi.update { it.copy(snapshot = snapshot) }
            }
        }
    }

    fun scan() {
        stopScan()
        refreshBonded()
        scanJob = viewModelScope.launch {
            mutableUi.update { it.copy(earbuds = emptyList()) }
            session.perform({ state -> mutableUi.update { it.copy(scan = state) } }) {
                withTimeoutOrNull(12_000) {
                    gatt.scan().collect { item ->
                        mutableUi.update { ui ->
                            ui.copy(
                                earbuds = (ui.earbuds.filterNot { it.address == item.address } + item)
                                    .sortedByDescending(Earbud::rssi)
                            )
                        }
                    }
                }
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        mutableUi.update { if (it.scan is UiState.Loading) it.copy(scan = UiState.Idle) else it }
    }

    fun bind(earbud: Earbud) {
        stopScan()
        binding.start(earbud)
    }

    fun cancelBinding() = binding.cancel()
}

data class BindUi(
    val bonded: List<BondedAudioDevice> = emptyList(),
    val snapshot: OfflineFindSnapshot? = null,
    val sppStatus: UiState<Unit> = UiState.Idle,
    val earbuds: List<Earbud> = emptyList(),
    val scan: UiState<Unit> = UiState.Idle
)
