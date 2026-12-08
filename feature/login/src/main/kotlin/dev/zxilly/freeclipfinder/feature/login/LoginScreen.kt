package dev.zxilly.freeclipfinder.feature.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zxilly.freeclipfinder.designsystem.Content
import dev.zxilly.freeclipfinder.designsystem.Page
import dev.zxilly.freeclipfinder.designsystem.R as DesignStrings
import dev.zxilly.freeclipfinder.designsystem.SecretField
import dev.zxilly.freeclipfinder.designsystem.StatusFeedback
import dev.zxilly.freeclipfinder.designsystem.errorText
import dev.zxilly.freeclipfinder.model.UiState

@Composable
fun LoginScreen(model: LoginViewModel, settings: () -> Unit) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val sites by model.sites.collectAsStateWithLifecycle()
    var mode by remember(ui.cookieMode) { mutableStateOf(ui.cookieMode) }
    var account by remember(ui.account) { mutableStateOf(ui.account) }
    var password by remember { mutableStateOf("") }
    var cookie by remember { mutableStateOf("") }
    val busy = ui.login is UiState.Loading
    Page(stringResource(R.string.app_name), action = {
        TextButton(onClick = settings, enabled = !busy) { Text(stringResource(DesignStrings.string.settings_title)) }
    }) { padding ->
        Content(padding) {
            Text(stringResource(R.string.login_title), style = MaterialTheme.typography.headlineMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!mode, { mode = false }, { Text(stringResource(R.string.login_account_mode)) }, enabled = !busy)
                FilterChip(mode, { mode = true }, { Text(stringResource(R.string.login_cookie_mode)) }, enabled = !busy)
            }
            if (mode) {
                SecretField(cookie, { cookie = it }, DesignStrings.string.cookie_label, !busy)
                Button(onClick = {
                    model.paste(cookie)
                    cookie = ""
                }, enabled = cookie.isNotBlank() && !busy) {
                    Text(stringResource(DesignStrings.string.login_use_cookie))
                }
            } else {
                OutlinedTextField(
                    account,
                    { account = it },
                    label = { Text(stringResource(R.string.account_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true
                )
                SecretField(password, { password = it }, R.string.password_label, !busy)
                Button(onClick = {
                    model.login(account, password)
                    password = ""
                }, enabled = account.isNotBlank() && password.isNotBlank() && !busy) {
                    Text(stringResource(R.string.login_submit))
                }
            }
            Feedback(ui.login)
        }
    }
    if (sites.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = model::cancelSite,
            title = { Text(stringResource(R.string.login_site_title)) },
            text = {
                Column(Modifier.heightIn(max = 290.dp).verticalScroll(rememberScrollState())) {
                    sites.forEach { choice ->
                        OutlinedButton(onClick = { model.selectSite(choice) }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.login_site, choice.siteId, choice.loginId))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = model::cancelSite) { Text(stringResource(DesignStrings.string.cancel)) } }
        )
    }
}

@Composable
private fun Feedback(state: UiState<*>, done: Int? = null) {
    val error = (state as? UiState.Error)?.error
    StatusFeedback(
        state is UiState.Loading,
        error?.let { errorText(it.code, it.problem.name, it.detail) },
        done.takeIf { state is UiState.Data }
    )
}
