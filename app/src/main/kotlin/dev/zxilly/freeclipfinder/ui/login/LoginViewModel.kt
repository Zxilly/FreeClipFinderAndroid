package dev.zxilly.freeclipfinder.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.zxilly.freeclipfinder.data.FinderRepository
import dev.zxilly.freeclipfinder.data.FinderSession
import dev.zxilly.freeclipfinder.model.LoginSite
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val repository: FinderRepository,
    private val session: FinderSession
) : ViewModel() {
    val ui = session.state
    private val mutableSites = MutableStateFlow<List<LoginSite>>(emptyList())
    val sites = mutableSites.asStateFlow()
    private val importingBrowser = MutableStateFlow(false)
    val browserBusy = importingBrowser.asStateFlow()
    private var siteChoice: CompletableDeferred<LoginSite>? = null
    private var loginJob: Job? = null

    fun login(account: String, password: String) = submitLogin {
        repository.login(account, password) { sites ->
            val choice = CompletableDeferred<LoginSite>()
            siteChoice = choice
            mutableSites.value = sites
            try {
                choice.await()
            } finally {
                siteChoice = null
                mutableSites.value = emptyList()
            }
        }
    }

    fun selectSite(site: LoginSite) {
        siteChoice?.complete(site)
    }
    fun cancelSite() {
        siteChoice?.completeExceptionally(ProtocolException("10000004", Problem.ACCOUNT))
    }

    fun paste(cookie: String) = submitLogin { repository.paste(cookie) }

    fun importBrowserCookie(cookie: String) {
        if (loginJob?.isActive == true) return
        loginJob = viewModelScope.launch {
            importingBrowser.value = true
            try {
                session.authenticate { repository.paste(cookie) }
            } finally {
                importingBrowser.value = false
            }
        }
    }

    private fun submitLogin(operation: suspend () -> Unit) {
        if (loginJob?.isActive == true) return
        loginJob = viewModelScope.launch { session.authenticate(operation) }
    }
}
