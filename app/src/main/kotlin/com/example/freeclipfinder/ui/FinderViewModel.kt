package com.example.freeclipfinder.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.freeclipfinder.ble.BindingController
import com.example.freeclipfinder.ble.BindingState
import com.example.freeclipfinder.ble.BindingStep
import com.example.freeclipfinder.ble.Earbud
import com.example.freeclipfinder.ble.GattClient
import com.example.freeclipfinder.data.FinderRepository
import com.example.freeclipfinder.protocol.*
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

sealed interface UiState<out T> {
  data object Idle : UiState<Nothing>
  data object Loading : UiState<Nothing>
  data class Data<T>(val value: T) : UiState<T>
  data class Error(val error: ProtocolException) : UiState<Nothing>
}

data class FinderUi(
  val signedIn: Boolean? = null,
  val account: String = "",
  val cookieMode: Boolean = false,
  val deviceId: String? = null,
  val refresh: Int = 15,
  val remaining: Long = 0,
  val hasToken: Boolean = false,
  val login: UiState<Unit> = UiState.Idle,
  val preferences: UiState<Unit> = UiState.Idle,
  val sites: List<LoginSite> = emptyList(),
  val devices: List<DeviceEntry> = emptyList(),
  val list: UiState<Unit> = UiState.Idle,
  val details: Map<String, DetailUi> = emptyMap(),
  val earbuds: List<Earbud> = emptyList(),
  val scan: UiState<Unit> = UiState.Idle,
)

data class DetailUi(
  val location: UiState<Unit> = UiState.Idle,
  val latestLocation: LocationResult? = null,
  val actions: UiState<Unit> = UiState.Idle,
  val keyNames: Map<String, String> = emptyMap(),
  val cooldown: Int = 0,
)

internal fun asProtocol(error: Exception): ProtocolException = when (error) {
  is ProtocolException -> error
  is SecurityException -> ProtocolException("PERMISSION_REQUIRED", Problem.ACCESS)
  is IOException -> ProtocolException("IO", Problem.NETWORK)
  else -> ProtocolException("LOCAL_ERROR", Problem.PROTOCOL)
}

@HiltViewModel
class FinderViewModel @Inject constructor(
  private val repository: FinderRepository,
  private val gatt: GattClient,
  private val binding: BindingController,
) : ViewModel() {
  private val mutableUi = MutableStateFlow(FinderUi())
  val ui = mutableUi.asStateFlow()
  val bindingState = binding.state
  private var siteChoice: CompletableDeferred<LoginSite>? = null
  private var loginJob: Job? = null
  private var autoRefresh: Job? = null
  private var scanJob: Job? = null
  private var listJob: Job? = null
  private val cooldowns = mutableMapOf<String, Job>()

  init {
    viewModelScope.launch {
      bindingState.collect { state ->
        if (state is BindingState.Complete || state is BindingState.Failed && state.step == BindingStep.KEY_ROLL) refreshDevices()
      }
    }
    viewModelScope.launch {
      try {
        updateSettings()
        if (mutableUi.value.signedIn == true) refreshDevices()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        mutableUi.update { it.copy(signedIn = false, login = UiState.Error(asProtocol(error))) }
      }
    }
  }

  fun login(account: String, password: String) = submitLogin {
    repository.login(account, password) { sites ->
      val choice = CompletableDeferred<LoginSite>()
      siteChoice = choice
      mutableUi.update { it.copy(sites = sites) }
      try {
        choice.await()
      } finally {
        siteChoice = null
        mutableUi.update { it.copy(sites = emptyList()) }
      }
    }
  }

  fun selectSite(site: LoginSite) { siteChoice?.complete(site) }
  fun cancelSite() {
    siteChoice?.completeExceptionally(ProtocolException("10000004", Problem.ACCOUNT))
  }

  fun paste(cookie: String) = submitLogin { repository.paste(cookie) }

  private fun submitLogin(operation: suspend () -> Unit) {
    if (loginJob?.isActive == true) return
    loginJob = viewModelScope.launch {
      perform({ state -> mutableUi.update { it.copy(login = state) } }) {
        operation()
        mutableUi.update { it.copy(devices = emptyList(), details = emptyMap()) }
        updateSettings()
        refreshDevices()
      }
    }
  }

  fun logout() = preferences {
    repository.logout()
    autoRefresh?.cancel()
    listJob?.cancel()
    mutableUi.update { it.copy(devices = emptyList(), details = emptyMap(), login = UiState.Idle) }
  }

  fun saveToken(value: String) = preferences { repository.setToken(value) }
  fun resetFingerprint() = preferences { repository.resetFingerprint() }
  fun saveRefresh(value: Int?) = preferences {
    if (value == null || value < 0) throw ProtocolException("REFRESH_INPUT", Problem.FORMAT)
    repository.refreshMinutes(value)
  }

  private fun preferences(operation: suspend () -> Unit) {
    if (mutableUi.value.preferences is UiState.Loading) return
    viewModelScope.launch {
      perform({ state -> mutableUi.update { it.copy(preferences = state) } }) {
        operation()
        updateSettings()
      }
    }
  }

  private suspend fun updateSettings() {
    val settings = repository.settings()
    val session = repository.sessionStatus()
    val previous = mutableUi.value
    mutableUi.update { it.copy(
      signedIn = session.valid, remaining = session.approximateRemainingMs, hasToken = session.hasToken,
      deviceId = settings.deviceId, refresh = settings.refreshMinutes, account = settings.account, cookieMode = settings.cookieMode,
    ) }
    if (previous.signedIn != session.valid || previous.refresh != settings.refreshMinutes) {
      autoRefresh?.cancel()
      if (session.valid && settings.refreshMinutes > 0) autoRefresh = viewModelScope.launch {
        while (true) {
          delay(settings.refreshMinutes.toLong() * 60_000)
          refreshDevices()
        }
      }
    }
  }

  fun refreshDevices() {
    if (listJob?.isActive == true || mutableUi.value.signedIn != true) return
    listJob = viewModelScope.launch {
      perform({ state -> mutableUi.update { it.copy(list = state) } }) {
        val items = repository.devices()
        mutableUi.update { it.copy(devices = items) }
      }
    }
  }

  fun loadDetail(entry: DeviceEntry) {
    viewModelScope.launch {
      perform({ state -> changeDetail(entry) { it.copy(actions = state) } }) { refreshKeys(entry) }
    }
  }

  fun locate(entry: DeviceEntry) {
    if (detail(entry).location is UiState.Loading) return
    viewModelScope.launch {
      changeDetail(entry) { it.copy(location = UiState.Loading) }
      try {
        val result = repository.locate(entry)
        changeDetail(entry) {
          val previous = it.latestLocation ?: LocationResult.parse(entry.device.locateResult)
          it.copy(location = UiState.Data(Unit), latestLocation = previous.merge(result))
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        val problem = report(error)
        changeDetail(entry) { it.copy(location = UiState.Error(problem)) }
      }
    }
  }

  fun ring(entry: DeviceEntry, stop: Boolean, near: Boolean) = detailAction(entry) {
    if (near) {
      val pairing = repository.pairedKeys(entry)
      val key = pairing.firstOrNull { it.fid == entry.device.id || it.fid == entry.device.sn }
        ?: pairing.firstOrNull { it.fid == it.sn }
        ?: pairing.firstOrNull()
        ?: throw ProtocolException("PAIRING_KEY_REQUIRED", Problem.MISSING)
      binding.sound(key, stop)
    } else {
      try {
        repository.ring(entry, stop)
      } finally {
        if (!stop) startCooldown(entry)
      }
    }
  }

  fun unpair(entry: DeviceEntry, fid: String, nearby: Boolean) = detailAction(entry) {
    val key = repository.pairedKeys(entry).firstOrNull { it.fid == fid }
      ?: throw ProtocolException("PAIRING_KEY_REQUIRED", Problem.MISSING)
    repository.unpair(key)
    refreshKeys(entry)
    refreshDevices()
    if (nearby) try {
      binding.unpairNearby(key)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      val cause = asProtocol(error)
      throw ProtocolException("BLE_UNPAIR_" + cause.code, cause.problem, cause.detail)
    }
  }

  private suspend fun refreshKeys(entry: DeviceEntry) {
    val keys = repository.pairedKeys(entry).associate { it.fid to it.displayName }
    changeDetail(entry) { it.copy(keyNames = keys) }
  }

  private fun startCooldown(entry: DeviceEntry) {
    cooldowns[entry.key]?.cancel()
    cooldowns[entry.key] = viewModelScope.launch {
      do {
        val remaining = ((repository.ringRemainingMillis(entry) + 999) / 1_000).toInt()
        changeDetail(entry) { it.copy(cooldown = remaining) }
        if (remaining > 0) delay(250)
      } while (remaining > 0)
    }
  }

  private fun detailAction(entry: DeviceEntry, operation: suspend () -> Unit) {
    if (detail(entry).actions is UiState.Loading) return
    viewModelScope.launch { perform({ state -> changeDetail(entry) { it.copy(actions = state) } }, operation) }
  }

  private fun detail(entry: DeviceEntry) = mutableUi.value.details[entry.key] ?: DetailUi()

  private fun changeDetail(entry: DeviceEntry, change: (DetailUi) -> DetailUi) {
    mutableUi.update { it.copy(details = it.details + (entry.key to change(it.details[entry.key] ?: DetailUi()))) }
  }

  fun scan() {
    stopScan()
    scanJob = viewModelScope.launch {
      mutableUi.update { it.copy(earbuds = emptyList()) }
      perform({ state -> mutableUi.update { it.copy(scan = state) } }) {
        withTimeoutOrNull(12_000) {
          gatt.scan().collect { item ->
            mutableUi.update { ui -> ui.copy(earbuds = (ui.earbuds.filterNot { it.address == item.address } + item)
              .sortedByDescending(Earbud::rssi)) }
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

  private suspend fun perform(set: (UiState<Unit>) -> Unit, operation: suspend () -> Unit) {
    set(UiState.Loading)
    try {
      operation()
      set(UiState.Data(Unit))
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      set(UiState.Error(report(error)))
    }
  }

  private fun report(error: Exception): ProtocolException {
    val problem = asProtocol(error)
    if (problem.problem == Problem.REAUTH && problem.code == "990") {
      autoRefresh?.cancel()
      mutableUi.update { it.copy(signedIn = false, devices = emptyList(), details = emptyMap(), login = UiState.Error(problem)) }
    }
    return problem
  }
}
