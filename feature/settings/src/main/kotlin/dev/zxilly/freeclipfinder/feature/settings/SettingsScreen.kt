package dev.zxilly.freeclipfinder.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zxilly.freeclipfinder.designsystem.Content
import dev.zxilly.freeclipfinder.designsystem.Page
import dev.zxilly.freeclipfinder.designsystem.Panel
import dev.zxilly.freeclipfinder.designsystem.R as DesignStrings
import dev.zxilly.freeclipfinder.designsystem.SecretField
import dev.zxilly.freeclipfinder.designsystem.StatusFeedback
import dev.zxilly.freeclipfinder.designsystem.errorText
import dev.zxilly.freeclipfinder.model.UiState

@Composable
fun SettingsScreen(model: SettingsViewModel, back: () -> Unit) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val preferences by model.preferences.collectAsStateWithLifecycle()
    var cookie by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var refresh by remember(ui.refresh) { mutableStateOf(ui.refresh.toString()) }
    val busy = preferences is UiState.Loading || ui.login is UiState.Loading
    Page(stringResource(DesignStrings.string.settings_title), back) { padding ->
        Content(padding) {
            Panel {
                Text(stringResource(R.string.settings_session), style = MaterialTheme.typography.titleLarge)
                Text(
                    if (ui.signedIn == true) {
                        stringResource(R.string.session_remaining, (ui.remaining + 3_599_999) / 3_600_000)
                    } else {
                        stringResource(R.string.session_inactive)
                    }
                )
                SecretField(cookie, { cookie = it }, DesignStrings.string.cookie_label, !busy)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        model.paste(cookie)
                        cookie = ""
                    }, enabled = !busy && cookie.isNotBlank()) { Text(stringResource(DesignStrings.string.login_use_cookie)) }
                    if (ui.signedIn == true) OutlinedButton(onClick = model::logout, enabled = !busy) { Text(stringResource(R.string.session_login_again)) }
                }
                Feedback(ui.login, R.string.settings_saved)
            }
            Panel {
                Text(stringResource(R.string.settings_advanced), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(if (ui.hasToken) R.string.token_saved else R.string.token_missing))
                SecretField(token, { token = it }, R.string.token_label, !busy)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        model.saveToken(token)
                        token = ""
                    }, enabled = !busy && token.isNotBlank()) { Text(stringResource(R.string.save)) }
                    if (ui.hasToken) OutlinedButton(onClick = { model.saveToken("") }, enabled = !busy) { Text(stringResource(R.string.token_clear)) }
                }
                OutlinedTextField(
                    refresh,
                    { refresh = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                    label = { Text(stringResource(R.string.refresh_interval)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
                OutlinedButton(onClick = { model.saveRefresh(refresh.toIntOrNull()) }, enabled = !busy) { Text(stringResource(R.string.refresh_save)) }
                HorizontalDivider()
                Text(stringResource(R.string.fingerprint_device))
                SelectionContainer { Text(ui.deviceId ?: stringResource(DesignStrings.string.unknown)) }
                OutlinedButton(onClick = model::resetFingerprint, enabled = !busy && ui.deviceId != null) {
                    Text(stringResource(R.string.fingerprint_reset))
                }
                Feedback(preferences, R.string.settings_saved)
            }
        }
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
