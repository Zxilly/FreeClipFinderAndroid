package dev.zxilly.freeclipfinder.data

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.UiState
import dev.zxilly.freeclipfinder.model.asProtocol
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

data class SessionUi(
    val signedIn: Boolean? = null,
    val revision: Long = 0,
    val account: String = "",
    val cookieMode: Boolean = false,
    val deviceId: String? = null,
    val refresh: Int = 15,
    val remaining: Long = 0,
    val hasToken: Boolean = false,
    val login: UiState<Unit> = UiState.Idle
)

@Singleton
class FinderSession @Inject constructor(private val repository: FinderRepository) {
    private val mutableState = MutableStateFlow(SessionUi())
    val state = mutableState.asStateFlow()
    private val login = Mutex()

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            try {
                updateSettings()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.update { it.copy(signedIn = false, login = UiState.Error(asProtocol(error))) }
            }
        }
    }

    suspend fun authenticate(operation: suspend () -> Unit) {
        if (!login.tryLock()) return
        try {
            perform({ status -> mutableState.update { it.copy(login = status) } }) {
                operation()
                updateSettings(resetDevices = true)
            }
        } catch (cancelled: CancellationException) {
            mutableState.update { if (it.login is UiState.Loading) it.copy(login = UiState.Idle) else it }
            throw cancelled
        } finally {
            login.unlock()
        }
    }

    suspend fun logout() {
        repository.logout()
        mutableState.update { it.copy(login = UiState.Idle) }
    }

    suspend fun updateSettings(resetDevices: Boolean = false) {
        val settings = repository.settings()
        val session = repository.sessionStatus()
        mutableState.update {
            val revision = if (resetDevices || it.signedIn != session.valid) it.revision + 1 else it.revision
            it.copy(
                signedIn = session.valid,
                revision = revision,
                remaining = session.approximateRemainingMs,
                hasToken = session.hasToken,
                deviceId = settings.deviceId,
                refresh = settings.refreshMinutes,
                account = settings.account,
                cookieMode = settings.cookieMode
            )
        }
    }

    suspend fun perform(set: (UiState<Unit>) -> Unit, operation: suspend () -> Unit) {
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

    fun report(error: Exception): ProtocolException {
        android.util.Log.e(
            "FinderError",
            "operation failed: ${error.javaClass.name}: ${error.message}",
            error
        )
        val problem = asProtocol(error)
        if (problem.problem == Problem.REAUTH && problem.code == "990") {
            mutableState.update {
                it.copy(
                    signedIn = false,
                    revision = if (it.signedIn == false) it.revision else it.revision + 1,
                    login = UiState.Error(problem)
                )
            }
        }
        return problem
    }
}
