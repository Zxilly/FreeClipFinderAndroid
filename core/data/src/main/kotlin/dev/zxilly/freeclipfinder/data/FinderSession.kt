package dev.zxilly.freeclipfinder.data

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.UiState
import dev.zxilly.freeclipfinder.model.asProtocol
import dev.zxilly.freeclipfinder.protocol.AccountLoginOutcome
import dev.zxilly.freeclipfinder.protocol.AccountSiteOption
import dev.zxilly.freeclipfinder.protocol.VerificationChannel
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

data class VerificationPrompt(
    val selected: VerificationChannel,
    val channels: List<VerificationChannel>
)

data class SessionUi(
    val signedIn: Boolean? = null,
    val revision: Long = 0,
    val account: String = "",
    val cookieMode: Boolean = false,
    val deviceId: String? = null,
    val refresh: Int = 15,
    val remaining: Long = 0,
    val hasToken: Boolean = false,
    val login: UiState<Unit> = UiState.Idle,
    val loginSites: List<AccountSiteOption> = emptyList(),
    val verification: VerificationPrompt? = null,
    val resend: UiState<Unit> = UiState.Idle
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

    suspend fun authenticateFlow(operation: suspend () -> AccountLoginOutcome) {
        if (!login.tryLock()) return
        try {
            mutableState.update { it.copy(login = UiState.Loading, resend = UiState.Idle) }
            when (val outcome = operation()) {
                is AccountLoginOutcome.SignedIn -> {
                    mutableState.update {
                        it.copy(login = UiState.Data(Unit), loginSites = emptyList(), verification = null, resend = UiState.Idle)
                    }
                    updateSettings(resetDevices = true)
                }

                is AccountLoginOutcome.ChooseAccount -> {
                    mutableState.update {
                        it.copy(login = UiState.Idle, loginSites = outcome.options, verification = null, resend = UiState.Idle)
                    }
                }

                is AccountLoginOutcome.VerificationRequired -> {
                    mutableState.update {
                        it.copy(
                            login = UiState.Idle,
                            loginSites = emptyList(),
                            verification = VerificationPrompt(outcome.selected, outcome.channels),
                            resend = UiState.Idle
                        )
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            mutableState.update { if (it.login is UiState.Loading) it.copy(login = UiState.Idle) else it }
            throw cancelled
        } catch (error: Exception) {
            val problem = report(error)
            val clearVerification = problem.code in SESSION_RESET_CODES ||
                (mutableState.value.verification != null && problem.problem != Problem.VERIFICATION && problem.problem != Problem.NETWORK && problem.problem != Problem.THROTTLED)
            mutableState.update {
                it.copy(
                    login = UiState.Error(problem),
                    verification = if (clearVerification) null else it.verification
                )
            }
        } finally {
            login.unlock()
        }
    }

    suspend fun resendVerificationCode(channel: VerificationChannel? = null) {
        if (!login.tryLock()) return
        try {
            mutableState.update { it.copy(resend = UiState.Loading) }
            val updated = repository.resendVerificationCode(channel)
            mutableState.update { current ->
                val prompt = current.verification?.let { existing ->
                    val list = existing.channels.map {
                        if (it.name == updated.name && it.accountType == updated.accountType) updated else it
                    }
                    VerificationPrompt(updated, list)
                }
                current.copy(verification = prompt, resend = UiState.Data(Unit), login = UiState.Idle)
            }
        } catch (cancelled: CancellationException) {
            mutableState.update { if (it.resend is UiState.Loading) it.copy(resend = UiState.Idle) else it }
            throw cancelled
        } catch (error: Exception) {
            val problem = report(error)
            val clearVerification = problem.code in SESSION_RESET_CODES
            mutableState.update {
                it.copy(
                    resend = UiState.Error(problem),
                    verification = if (clearVerification) null else it.verification
                )
            }
        } finally {
            login.unlock()
        }
    }

    fun cancelLoginChallenge() {
        repository.clearLoginFlow()
        mutableState.update {
            it.copy(login = UiState.Idle, loginSites = emptyList(), verification = null, resend = UiState.Idle)
        }
    }

    suspend fun logout() {
        repository.logout()
        mutableState.update {
            it.copy(login = UiState.Idle, loginSites = emptyList(), verification = null, resend = UiState.Idle)
        }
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
        return asProtocol(error)
    }

    private companion object {
        val SESSION_RESET_CODES = setOf("70008804", "70001101", "LOGIN_SESSION_EXPIRED")
    }
}
