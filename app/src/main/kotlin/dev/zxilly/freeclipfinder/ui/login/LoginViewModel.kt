package dev.zxilly.freeclipfinder.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.zxilly.freeclipfinder.data.FinderRepository
import dev.zxilly.freeclipfinder.data.FinderSession
import dev.zxilly.freeclipfinder.protocol.AccountSiteOption
import dev.zxilly.freeclipfinder.protocol.VerificationChannel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val repository: FinderRepository,
    private val session: FinderSession
) : ViewModel() {
    val ui = session.state
    private var loginJob: Job? = null

    fun login(account: String, password: String, selectedOption: AccountSiteOption? = null) = submit {
        session.authenticateFlow { repository.login(account, password, selectedOption) }
    }

    fun verify(account: String, password: String, code: String) = submit {
        session.authenticateFlow { repository.verifyLogin(account, password, code) }
    }

    fun resendCode(channel: VerificationChannel? = null) = submit {
        session.resendVerificationCode(channel)
    }

    fun cancelChallenge() {
        loginJob?.cancel()
        loginJob = null
        session.cancelLoginChallenge()
    }

    private fun submit(operation: suspend () -> Unit) {
        if (loginJob?.isActive == true) return
        loginJob = viewModelScope.launch { operation() }
    }
}
