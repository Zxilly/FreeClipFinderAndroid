package dev.zxilly.freeclipfinder.ui.devices

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.zxilly.freeclipfinder.ble.BindingController
import dev.zxilly.freeclipfinder.ble.BindingState
import dev.zxilly.freeclipfinder.data.FinderRepository
import dev.zxilly.freeclipfinder.data.FinderSession
import dev.zxilly.freeclipfinder.model.DeviceEntry
import dev.zxilly.freeclipfinder.model.DeviceGroup
import dev.zxilly.freeclipfinder.model.LocationResult
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.UiState
import dev.zxilly.freeclipfinder.model.asProtocol
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@HiltViewModel
class DevicesViewModel @Inject constructor(
    private val repository: FinderRepository,
    private val session: FinderSession,
    private val binding: BindingController
) : ViewModel() {
    private val mutableUi = MutableStateFlow(DevicesUi())
    val ui = mutableUi.asStateFlow()
    private val refresh = DeviceRefresh(viewModelScope, ::syncDevices, ::fetchLocation)
    private val cooldowns = mutableMapOf<String, Job>()
    private var visible = false
    private var selectedKey: String? = null

    init {
        viewModelScope.launch {
            var revision = -1L
            session.state.collect { state ->
                if (revision != state.revision) {
                    revision = state.revision
                    refresh.configure(false, 0)
                    cooldowns.values.forEach { it.cancel() }
                    cooldowns.clear()
                    mutableUi.value = DevicesUi()
                }
                updateRefresh()
            }
        }
        viewModelScope.launch {
            binding.state.collect { updateRefresh() }
        }
    }

    fun setVisible(value: Boolean) {
        visible = value
        updateRefresh()
    }

    private fun updateRefresh() {
        val state = session.state.value
        val active = visible && state.signedIn == true && binding.state.value !is BindingState.Running
        refresh.configure(active, state.refresh)
        if (!active) mutableUi.update { it.stopLoading() }
    }

    fun selectDetail(key: String?) {
        selectedKey = key
        val entry = mutableUi.value.devices.firstOrNull { it.key == key } ?: return
        if (detail(entry).canLocate(entry)) refresh.locate(entry)
    }

    fun refreshDevices() = refresh.refresh()

    private suspend fun syncDevices() {
        session.perform({ state -> mutableUi.update { it.withListStatus(state) } }) {
            // Publish locally paired devices before attempting the network. Keep them
            // visible (including newly bound devices) even if the cloud is unreachable.
            val local = repository.localDevices()
            val cached = repository.cachedLocations()
            if (local.isNotEmpty()) {
                val current = mutableUi.value.devices
                val byKey = current.associateBy { it.key }
                val combined = current + local.filterNot { it.key in byKey }
                showDevices(combined, cached, synced = false)
            }
            val items = withTimeoutOrNull(60_000) { repository.devices() }
                ?: throw ProtocolException("DEVICES_TIMEOUT", Problem.NETWORK)
            showDevices(items, cached, synced = true)
        }
        currentCoroutineContext().ensureActive()
        // The catalog and the offline reports use separate requests. A catalog
        // outage need not block lookups for devices already paired on this phone.
        for (entry in mutableUi.value.lookupTargets(selectedKey)) {
            refresh.locate(entry, fromList = true)
        }
    }

    private suspend fun showDevices(items: List<DeviceEntry>, cached: Map<String, LocationResult>, synced: Boolean) {
        val names = items.associate { entry ->
            entry.key to repository.pairedKeys(entry).associate { it.fid to it.displayName }
        }
        currentCoroutineContext().ensureActive()
        mutableUi.update { it.withDevices(items, names, cached, if (synced) System.currentTimeMillis() else null) }
    }

    fun locate(entry: DeviceEntry) {
        if (detail(entry).canLocate(entry)) refresh.locate(entry)
    }

    private suspend fun fetchLocation(entry: DeviceEntry) {
        changeDetail(entry) { it.copy(location = UiState.Loading) }
        try {
            val result = withTimeoutOrNull(90_000) { repository.locate(entry) }
                ?: throw ProtocolException("LOCATE_TIMEOUT", Problem.NETWORK)
            currentCoroutineContext().ensureActive()
            changeDetail(entry) { it.withLocation(entry, result, System.currentTimeMillis()) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            val problem = session.report(error)
            changeDetail(entry) { it.copy(location = UiState.Error(problem)) }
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
        val names = repository.pairedKeys(entry).associate { it.fid to it.displayName }
        changeDetail(entry) {
            if (names.isEmpty()) DetailUi(actions = it.actions) else it.copy(keyNames = names, location = UiState.Idle)
        }
        // A list fetch started before unpairing may still contain the old keys.
        refresh.configure(false, 0)
        mutableUi.update { it.stopLoading() }
        updateRefresh()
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
        mutableUi.update { current ->
            val detail = current.details[entry.key] ?: return@update current
            current.copy(details = current.details + (entry.key to change(detail)))
        }
    }
}
data class DevicesUi(
    val devices: List<DeviceEntry> = emptyList(),
    val list: UiState<Unit> = UiState.Idle,
    val details: Map<String, DetailUi> = emptyMap(),
    val lastSync: Long? = null
) {
    val refreshing get() = list is UiState.Loading || details.values.any { it.location is UiState.Loading }

    internal fun lookupTargets(selected: String?): List<DeviceEntry> {
        val failure = list as? UiState.Error
        if (failure != null && failure.error.problem != Problem.NETWORK) return emptyList()
        return devices.filter { entry ->
            val detail = details[entry.key] ?: return@filter false
            detail.keyNames.isNotEmpty() || (failure == null && entry.key == selected && detail.canLocate(entry))
        }.sortedByDescending { it.key == selected }
    }

    internal fun withListStatus(state: UiState<Unit>): DevicesUi {
        if (state !is UiState.Error) return copy(list = state)
        // Keep the previous fix marked as cached until an independent lookup succeeds.
        return copy(
            list = state,
            details = details.mapValues { (_, detail) ->
                detail.copy(location = state, latestLocation = detail.latestLocation?.copy(stale = true))
            }
        )
    }

    internal fun stopLoading() = copy(
        list = if (list is UiState.Loading) UiState.Idle else list,
        details = details.mapValues { (_, detail) ->
            if (detail.location is UiState.Loading) detail.copy(location = UiState.Idle) else detail
        }
    )

    internal fun withDevices(
        items: List<DeviceEntry>,
        names: Map<String, Map<String, String>>,
        cached: Map<String, LocationResult>,
        syncedAt: Long?
    ): DevicesUi {
        val updated = items.associate { entry ->
            val current = details[entry.key] ?: DetailUi()
            val keys = names[entry.key].orEmpty()
            val next = if (entry.group == DeviceGroup.TAG && keys.isEmpty()) {
                DetailUi(actions = current.actions)
            } else {
                val known = current.latestLocation ?: cached[entry.key] ?: LocationResult()
                current.copy(keyNames = keys, latestLocation = known.merge(entry.device.locateResult))
            }
            entry.key to next
        }
        return copy(devices = items, details = updated, lastSync = syncedAt ?: lastSync)
    }
}

data class DetailUi(
    val location: UiState<Unit> = UiState.Idle,
    val latestLocation: LocationResult? = null,
    val actions: UiState<Unit> = UiState.Idle,
    val keyNames: Map<String, String> = emptyMap(),
    val checkedAt: Long? = null,
    val cooldown: Int = 0,
    val ring: SoundMethod? = null,
    val sentStop: Boolean = false
) {
    fun canLocate(entry: DeviceEntry) = keyNames.isNotEmpty() || entry.group != DeviceGroup.TAG

    internal fun withLocation(entry: DeviceEntry, result: LocationResult, time: Long): DetailUi {
        val known = latestLocation ?: entry.device.locateResult
        val merged = known.merge(result)
        val retained = result.positions.isEmpty() || result.predates(known.positions.mapNotNull { it.time }.maxOrNull())
        return copy(
            location = UiState.Data(Unit),
            latestLocation = if (retained && merged.positions.isNotEmpty()) merged.copy(stale = true) else merged,
            checkedAt = time
        )
    }
}

enum class SoundMethod { REMOTE, NEARBY }
