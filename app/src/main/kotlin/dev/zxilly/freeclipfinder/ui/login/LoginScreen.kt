package dev.zxilly.freeclipfinder.ui.login

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zxilly.freeclipfinder.R
import dev.zxilly.freeclipfinder.model.UiState
import dev.zxilly.freeclipfinder.ui.components.Content
import dev.zxilly.freeclipfinder.ui.components.FinderButton
import dev.zxilly.freeclipfinder.ui.components.FinderFeedback
import dev.zxilly.freeclipfinder.ui.components.FinderIcon
import dev.zxilly.freeclipfinder.ui.components.Page
import dev.zxilly.freeclipfinder.ui.components.SecretField
import dev.zxilly.freeclipfinder.ui.theme.AcousticArch
import dev.zxilly.freeclipfinder.ui.theme.LocalFinderColors
import dev.zxilly.freeclipfinder.ui.theme.acousticGlow

@Composable
fun LoginScreen(model: LoginViewModel, settings: () -> Unit, browser: () -> Unit) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val sites by model.sites.collectAsStateWithLifecycle()
    var mode by rememberSaveable(ui.cookieMode) { mutableStateOf(ui.cookieMode) }
    var account by rememberSaveable(ui.account) { mutableStateOf(ui.account) }
    var password by remember { mutableStateOf("") }
    var cookie by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val busy = ui.login is UiState.Loading
    val submit = !busy && if (mode) cookie.isNotBlank() else account.isNotBlank() && password.isNotBlank()
    val browserBusy by model.browserBusy.collectAsStateWithLifecycle()
    val verification = (ui.login as? UiState.Error)?.error?.problem.let { it == dev.zxilly.freeclipfinder.model.Problem.VERIFICATION }
    fun signIn() {
        if (!submit) return
        if (mode) {
            model.paste(cookie)
            cookie = ""
        } else {
            model.login(account, password)
            password = ""
            visible = false
        }
    }
    val colors = MaterialTheme.colorScheme
    val dark = LocalFinderColors.current.dark
    Page(
        "",
        action = {
            TextButton(onClick = settings, enabled = !busy) { Text(stringResource(R.string.settings_title)) }
        },
        background = Modifier.acousticGlow(
            220.dp,
            colors.primary.copy(alpha = if (dark) 0.26f else 0.14f),
            colors.tertiary.copy(alpha = if (dark) 0.14f else 0.08f),
            androidx.compose.ui.geometry.Offset(0.5f, 0.13f)
        ),
        barColor = Color.Transparent
    ) { padding ->
        Content(padding) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier.size(72.dp).background(colors.primaryContainer, AcousticArch),
                    contentAlignment = Alignment.Center
                ) { FinderIcon(R.drawable.finder_earbuds, modifier = Modifier.size(34.dp), tint = colors.onPrimaryContainer) }
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLargeEmphasized, textAlign = TextAlign.Center)
                Text(stringResource(R.string.login_tagline), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow)
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.login_title), style = MaterialTheme.typography.titleMediumEmphasized)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!mode, { mode = false }, { Text(stringResource(R.string.login_account_mode)) }, enabled = !busy)
                        FilterChip(mode, { mode = true }, { Text(stringResource(R.string.login_cookie_mode)) }, enabled = !busy)
                    }
                    if (mode) {
                        SecretField(cookie, { cookie = it }, R.string.cookie_label, !busy)
                    } else {
                        OutlinedTextField(
                            account, { account = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                            label = { Text(stringResource(R.string.account_label)) }, shape = MaterialTheme.shapes.medium,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                            trailingIcon = if (account.isEmpty()) {
                                null
                            } else {
                                { IconButton(onClick = { account = "" }, enabled = !busy) { FinderIcon(R.drawable.finder_close, stringResource(R.string.login_clear_account)) } }
                            }
                        )
                        OutlinedTextField(
                            password, { password = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                            label = { Text(stringResource(R.string.password_label)) }, shape = MaterialTheme.shapes.medium,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { signIn() }),
                            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { visible = !visible }, enabled = !busy) {
                                    FinderIcon(
                                        if (visible) R.drawable.finder_hide else R.drawable.finder_eye,
                                        stringResource(if (visible) R.string.login_hide_password else R.string.login_show_password)
                                    )
                                }
                            }
                        )
                    }
                    FinderFeedback(ui.login, showLoading = false)
                    FinderButton(
                        stringResource(if (mode) R.string.login_use_cookie else R.string.login_submit),
                        ::signIn,
                        Modifier.fillMaxWidth(),
                        enabled = submit,
                        busyLabel = if (busy || browserBusy) stringResource(if (browserBusy) R.string.login_browser_sync else R.string.login_submit) else null
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HorizontalDivider(Modifier.weight(1f))
                Text(stringResource(R.string.login_or), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                HorizontalDivider(Modifier.weight(1f))
            }
            FinderButton(
                stringResource(R.string.login_browser),
                browser,
                Modifier.fillMaxWidth(),
                enabled = !busy && !browserBusy,
                tonal = !verification,
                icon = R.drawable.finder_globe
            )
            Text(
                stringResource(R.string.login_browser_hint),
                Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
    if (sites.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = model::cancelSite,
            title = { Text(stringResource(R.string.login_site_title), style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(Modifier.heightIn(max = 290.dp).verticalScroll(rememberScrollState())) {
                    sites.forEach { choice ->
                        OutlinedButton(onClick = { model.selectSite(choice) }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.login_site, choice.siteId, choice.loginId))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = model::cancelSite) { Text(stringResource(R.string.cancel)) } }
        )
    }
}
