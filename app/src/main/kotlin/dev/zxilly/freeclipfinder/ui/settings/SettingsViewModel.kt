package dev.zxilly.freeclipfinder.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.zxilly.freeclipfinder.data.FinderRepository
import dev.zxilly.freeclipfinder.data.FinderSession
import dev.zxilly.freeclipfinder.data.PairingKeyExport
import dev.zxilly.freeclipfinder.data.PairingKeyImport
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.UiState
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: FinderRepository,
    private val session: FinderSession
) : ViewModel() {
    val ui = session.state
    private val mutablePreferences = MutableStateFlow<UiState<Unit>>(UiState.Idle)
    val preferences = mutablePreferences.asStateFlow()

    private val mutableKeyExport = MutableStateFlow<PairingKeyExport?>(null)
    val keyExport = mutableKeyExport.asStateFlow()

    private val mutableKeyTransfer = MutableStateFlow<UiState<PairingKeyImport>>(UiState.Idle)
    val keyTransfer = mutableKeyTransfer.asStateFlow()

    fun logout() = preferences { session.logout() }

    fun saveToken(value: String) = preferences { repository.setToken(value) }
    fun resetFingerprint() = preferences { repository.resetFingerprint() }
    fun saveRefresh(value: Int?) = preferences {
        if (value == null || value < 0) throw ProtocolException("REFRESH_INPUT", Problem.FORMAT)
        repository.refreshMinutes(value)
    }

    fun exportPairingKeys() {
        if (mutableKeyTransfer.value is UiState.Loading) return
        viewModelScope.launch {
            mutableKeyTransfer.value = UiState.Loading
            try {
                mutableKeyExport.value = repository.exportPairingKeys()
                mutableKeyTransfer.value = UiState.Idle
            } catch (cancelled: CancellationException) {
                mutableKeyTransfer.value = UiState.Idle
                throw cancelled
            } catch (error: Exception) {
                mutableKeyTransfer.value = UiState.Error(session.report(error))
            }
        }
    }

    fun dismissKeyExport() {
        mutableKeyExport.value = null
    }

    fun importPairingKeys(payload: String) {
        if (mutableKeyTransfer.value is UiState.Loading) return
        viewModelScope.launch {
            mutableKeyTransfer.value = UiState.Loading
            try {
                val imported = repository.importPairingKeys(payload)
                session.updateSettings(resetDevices = true)
                mutableKeyTransfer.value = UiState.Data(imported)
            } catch (cancelled: CancellationException) {
                mutableKeyTransfer.value = UiState.Idle
                throw cancelled
            } catch (error: Exception) {
                mutableKeyTransfer.value = UiState.Error(session.report(error))
            }
        }
    }

    private fun preferences(operation: suspend () -> Unit) {
        if (mutablePreferences.value is UiState.Loading) return
        viewModelScope.launch {
            session.perform({ state -> mutablePreferences.value = state }) {
                operation()
                session.updateSettings()
            }
        }
    }
}
