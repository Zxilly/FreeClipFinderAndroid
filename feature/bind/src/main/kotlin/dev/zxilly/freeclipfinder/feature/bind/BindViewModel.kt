package dev.zxilly.freeclipfinder.feature.bind

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.zxilly.freeclipfinder.ble.BindingController
import dev.zxilly.freeclipfinder.ble.Earbud
import dev.zxilly.freeclipfinder.ble.GattClient
import dev.zxilly.freeclipfinder.data.FinderSession
import dev.zxilly.freeclipfinder.model.UiState
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@HiltViewModel
class BindViewModel @Inject constructor(
    private val gatt: GattClient,
    private val binding: BindingController,
    private val session: FinderSession
) : ViewModel() {
    private val mutableUi = MutableStateFlow(BindUi())
    val ui = mutableUi.asStateFlow()
    val bindingState = binding.state
    private var scanJob: Job? = null

    fun scan() {
        stopScan()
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
    val earbuds: List<Earbud> = emptyList(),
    val scan: UiState<Unit> = UiState.Idle
)
