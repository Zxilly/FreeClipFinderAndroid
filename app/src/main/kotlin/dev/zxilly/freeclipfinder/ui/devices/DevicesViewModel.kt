package dev.zxilly.freeclipfinder.ui.devices

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.zxilly.freeclipfinder.ble.BindingController
import dev.zxilly.freeclipfinder.ble.BindingState
import dev.zxilly.freeclipfinder.ble.BindingStep
import dev.zxilly.freeclipfinder.data.FinderRepository
import dev.zxilly.freeclipfinder.data.FinderSession
import dev.zxilly.freeclipfinder.model.DeviceEntry
import dev.zxilly.freeclipfinder.model.LocationResult
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.UiState
import dev.zxilly.freeclipfinder.model.asProtocol
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class DevicesViewModel @Inject constructor(
    private val repository: FinderRepository,
    private val session: FinderSession,
    private val binding: BindingController
) : ViewModel() {
    private val mutableUi = MutableStateFlow(DevicesUi())
    val ui = mutableUi.asStateFlow()
    private var autoRefresh: Job? = null
    private var listJob: Job? = null
    private val cooldowns = mutableMapOf<String, Job>()

    init {
        viewModelScope.launch {
            binding.state.collect { state ->
                if (state is BindingState.Complete || (state is BindingState.Failed && state.step == BindingStep.KEY_ROLL)) refreshDevices()
            }
        }
        viewModelScope.launch {
            var revision = -1L
            var previousRefresh: Pair<Boolean?, Int>? = null
            session.state.collect { state ->
                if (revision != state.revision) {
                    revision = state.revision
                    listJob?.cancel()
                    listJob = null
                    cooldowns.values.forEach { it.cancel() }
                    cooldowns.clear()
                    mutableUi.value = DevicesUi()
                    if (state.signedIn == true) refreshDevices()
                }
                val timer = state.signedIn to state.refresh
                if (timer != previousRefresh) {
                    previousRefresh = timer
                    autoRefresh?.cancel()
                    if (state.signedIn == true && state.refresh > 0) {
                        autoRefresh = viewModelScope.launch {
                            while (true) {
                                delay(state.refresh.toLong() * 60_000)
                                refreshDevices()
                            }
                        }
                    }
                }
            }
        }
    }

    fun refreshDevices() {
        if (listJob?.isActive == true || session.state.value.signedIn != true) return
        listJob = viewModelScope.launch {
            session.perform({ state -> mutableUi.update { it.copy(list = state) } }) {
                val items = repository.devices()
                val cached = repository.cachedLocations()
                val keysByDevice = items.associate { entry ->
                    entry.key to repository.pairedKeys(entry).associate { it.fid to it.displayName }
                }
                mutableUi.update { current ->
                    val mergedDetails = current.details.toMutableMap()
                    for (entry in items) {
                        val existing = mergedDetails[entry.key] ?: DetailUi()
                        val keyNames = keysByDevice[entry.key].orEmpty()
                        val location = existing.latestLocation ?: cached[entry.key]
                        mergedDetails[entry.key] = existing.copy(
                            keyNames = keyNames,
                            latestLocation = location
                        )
                    }
                    current.copy(devices = items, details = mergedDetails, lastSync = System.currentTimeMillis())
                }
                for (entry in items) {
                    if (keysByDevice[entry.key].orEmpty().isNotEmpty()) {
                        locate(entry)
                    }
                }
            }
        }
    }

    fun loadDetail(entry: DeviceEntry) {
        viewModelScope.launch {
            session.perform({ state -> changeDetail(entry) { it.copy(keyStatus = state) } }) {
                val keys = refreshKeys(entry)
                val current = detail(entry)
                if (current.latestLocation?.positions.isNullOrEmpty() &&
                    current.location !is UiState.Loading &&
                    (keys.isNotEmpty() || entry.group != dev.zxilly.freeclipfinder.model.DeviceGroup.TAG)
                ) {
                    locate(entry)
                }
            }
        }
    }

    fun locate(entry: DeviceEntry) {
        if (detail(entry).location is UiState.Loading) return
        viewModelScope.launch {
            changeDetail(entry) { it.copy(location = UiState.Loading) }
            try {
                val result = repository.locate(entry)
                changeDetail(entry) {
                    val previous = it.latestLocation ?: entry.device.locateResult
                    it.copy(location = UiState.Data(Unit), latestLocation = previous.merge(result))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val problem = session.report(error)
                changeDetail(entry) { it.copy(location = UiState.Error(problem)) }
            }
        }
    }

    fun ring(entry: DeviceEntry, stop: Boolean, near: Boolean) = detailAction(entry) {
        if (near) {
            val pairing = repository.pairedKeys(entry)
            if (pairing.isEmpty()) throw ProtocolException("PAIRING_KEY_REQUIRED", Problem.MISSING)
            binding.sound(pairing, stop)
        } else {
            try {
                repository.ring(entry, stop)
            } finally {
                if (!stop) startCooldown(entry)
            }
        }
        changeDetail(entry) {
            it.copy(
                ring = if (stop) {
                    null
                } else if (near) {
                    SoundMethod.NEARBY
                } else {
                    SoundMethod.REMOTE
                },
                sentStop = stop
            )
        }
    }

    fun unpair(entry: DeviceEntry, fid: String, nearby: Boolean) = detailAction(entry) {
        val key = repository.pairedKeys(entry).firstOrNull { it.fid == fid }
            ?: throw ProtocolException("PAIRING_KEY_REQUIRED", Problem.MISSING)
        repository.unpair(key)
        refreshKeys(entry)
        refreshDevices()
        if (nearby) {
            try {
                binding.unpairNearby(key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val cause = asProtocol(error)
                throw ProtocolException("BLE_UNPAIR_" + cause.code, cause.problem, cause.detail)
            }
        }
    }

    private suspend fun refreshKeys(entry: DeviceEntry): Map<String, String> {
        val keys = repository.pairedKeys(entry).associate { it.fid to it.displayName }
        changeDetail(entry) { it.copy(keyNames = keys) }
        return keys
    }

    private fun startCooldown(entry: DeviceEntry) {
        cooldowns[entry.key]?.cancel()
        cooldowns[entry.key] = viewModelScope.launch {
            do {
                val remaining = ((repository.ringRemainingMillis(entry) + 999) / 1_000).toInt()
                changeDetail(entry) { it.copy(cooldown = remaining, ring = if (remaining == 0 && it.ring == SoundMethod.REMOTE) null else it.ring) }
                if (remaining > 0) delay(250)
            } while (remaining > 0)
        }
    }

    private fun detailAction(entry: DeviceEntry, operation: suspend () -> Unit) {
        if (detail(entry).actions is UiState.Loading) return
        viewModelScope.launch { session.perform({ state -> changeDetail(entry) { it.copy(actions = state) } }, operation) }
    }

    private fun detail(entry: DeviceEntry) = mutableUi.value.details[entry.key] ?: DetailUi()

    private fun changeDetail(entry: DeviceEntry, change: (DetailUi) -> DetailUi) {
        mutableUi.update { it.copy(details = it.details + (entry.key to change(it.details[entry.key] ?: DetailUi()))) }
    }
}
data class DevicesUi(
    val devices: List<DeviceEntry> = emptyList(),
    val list: UiState<Unit> = UiState.Idle,
    val details: Map<String, DetailUi> = emptyMap(),
    val lastSync: Long? = null
)

data class DetailUi(
    val location: UiState<Unit> = UiState.Idle,
    val latestLocation: LocationResult? = null,
    val actions: UiState<Unit> = UiState.Idle,
    val keyNames: Map<String, String> = emptyMap(),
    val keyStatus: UiState<Unit> = UiState.Idle,
    val cooldown: Int = 0,
    val ring: SoundMethod? = null,
    val sentStop: Boolean = false
)

enum class SoundMethod { REMOTE, NEARBY }
