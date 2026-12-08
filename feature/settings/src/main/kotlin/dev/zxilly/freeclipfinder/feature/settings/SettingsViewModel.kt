package dev.zxilly.freeclipfinder.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.zxilly.freeclipfinder.data.FinderRepository
import dev.zxilly.freeclipfinder.data.FinderSession
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.UiState
import javax.inject.Inject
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

    fun logout() = preferences { session.logout() }

    fun paste(cookie: String) {
        viewModelScope.launch { session.authenticate { repository.paste(cookie) } }
    }

    fun saveToken(value: String) = preferences { repository.setToken(value) }
    fun resetFingerprint() = preferences { repository.resetFingerprint() }
    fun saveRefresh(value: Int?) = preferences {
        if (value == null || value < 0) throw ProtocolException("REFRESH_INPUT", Problem.FORMAT)
        repository.refreshMinutes(value)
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
