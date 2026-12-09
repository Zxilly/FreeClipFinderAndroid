package dev.zxilly.freeclipfinder.ui.login

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import dev.zxilly.freeclipfinder.ui.theme.AcousticArch
import dev.zxilly.freeclipfinder.ui.theme.LocalFinderColors
import dev.zxilly.freeclipfinder.ui.theme.acousticGlow
import kotlinx.coroutines.delay

@Composable
fun LoginScreen(model: LoginViewModel, settings: () -> Unit) {
    val ui by model.ui.collectAsStateWithLifecycle()
    var account by rememberSaveable(ui.account) { mutableStateOf(ui.account) }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var resendCooldown by remember { mutableIntStateOf(0) }

    val verification = ui.verification
    val sites = ui.loginSites
    val busy = ui.login is UiState.Loading || ui.resend is UiState.Loading
    val inChallenge = verification != null || sites.isNotEmpty()
    val canSubmit = !busy && account.isNotBlank() && password.isNotBlank() &&
        (verification == null || code.isNotBlank()) && sites.isEmpty()

    LaunchedEffect(verification?.selected?.name, verification?.selected?.accountType) {
        if (verification != null) {
            resendCooldown = 60
        } else {
            resendCooldown = 0
            code = ""
        }
    }

    LaunchedEffect(resendCooldown) {
        if (resendCooldown > 0) {
            delay(1_000)
            resendCooldown -= 1
        }
    }

    fun signIn() {
        if (!canSubmit) return
        visible = false
        if (verification != null) {
            model.verify(account, password, code)
        } else {
            model.login(account, password)
        }
    }

    val colors = MaterialTheme.colorScheme
    val dark = LocalFinderColors.current.dark
    Page(
        "",
        action = {
            TextButton(onClick = settings, enabled = !busy, modifier = Modifier.padding(end = 4.dp)) {
                Text(stringResource(R.string.settings_title))
            }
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
                    OutlinedTextField(
                        account,
                        {
                            account = it
                            if (inChallenge) model.cancelChallenge()
                        },
                        Modifier.fillMaxWidth(),
                        enabled = !busy && !inChallenge,
                        singleLine = true,
                        label = { Text(stringResource(R.string.account_label)) },
                        shape = MaterialTheme.shapes.medium,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                        trailingIcon = if (account.isEmpty() || inChallenge) {
                            null
                        } else {
                            { IconButton(onClick = { account = "" }, enabled = !busy) { FinderIcon(R.drawable.finder_close, stringResource(R.string.login_clear_account)) } }
                        }
                    )
                    OutlinedTextField(
                        password,
                        { password = it },
                        Modifier.fillMaxWidth(),
                        enabled = !busy && !inChallenge,
                        singleLine = true,
                        label = { Text(stringResource(R.string.password_label)) },
                        shape = MaterialTheme.shapes.medium,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { signIn() }),
                        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { visible = !visible }, enabled = !busy && !inChallenge) {
                                FinderIcon(
                                    if (visible) R.drawable.finder_hide else R.drawable.finder_eye,
                                    stringResource(if (visible) R.string.login_hide_password else R.string.login_show_password)
                                )
                            }
                        }
                    )

                    if (sites.isNotEmpty()) {
                        Text(stringResource(R.string.login_site_title), style = MaterialTheme.typography.titleSmall)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (option in sites) {
                                val label = option.nickName.ifBlank { option.loginId.ifBlank { account } }
                                val meta = listOfNotNull(
                                    option.countryCode.takeIf(String::isNotBlank)?.let { "+$it" },
                                    option.regCountryCode.takeIf(String::isNotBlank)
                                ).joinToString(" · ")
                                OutlinedButton(
                                    onClick = { model.login(account, password, option) },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        if (meta.isNotEmpty()) "$label ($meta)" else stringResource(R.string.login_site, option.siteId.toString(), label),
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        TextButton(onClick = model::cancelChallenge, enabled = !busy) {
                            Text(stringResource(R.string.cancel))
                        }
                    }

                    if (verification != null) {
                        Text(
                            stringResource(R.string.login_code_sent_to, verification.selected.name),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.primary
                        )
                        if (verification.channels.size > 1) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                for (channel in verification.channels) {
                                    val selected = channel.name == verification.selected.name &&
                                        channel.accountType == verification.selected.accountType
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            if (!selected && !busy) {
                                                code = ""
                                                model.resendCode(channel)
                                                resendCooldown = 60
                                            }
                                        },
                                        enabled = !busy,
                                        label = {
                                            Text(
                                                stringResource(
                                                    if (channel.isEmail) R.string.login_channel_email else R.string.login_channel_sms,
                                                    channel.name
                                                )
                                            )
                                        }
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            code,
                            { code = it },
                            Modifier.fillMaxWidth(),
                            enabled = !busy,
                            singleLine = true,
                            label = { Text(stringResource(R.string.login_code)) },
                            shape = MaterialTheme.shapes.medium,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { signIn() })
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = {
                                    model.resendCode(verification.selected)
                                    resendCooldown = 60
                                },
                                enabled = !busy && resendCooldown == 0
                            ) {
                                Text(
                                    if (resendCooldown > 0) {
                                        stringResource(R.string.login_resend_wait, resendCooldown)
                                    } else {
                                        stringResource(R.string.login_resend_code)
                                    }
                                )
                            }
                            TextButton(onClick = model::cancelChallenge, enabled = !busy) {
                                Text(stringResource(R.string.cancel))
                            }
                        }
                        FinderFeedback(ui.resend, done = R.string.login_code_resent, showLoading = false)
                    }

                    FinderFeedback(ui.login, showLoading = false)
                    if (sites.isEmpty()) {
                        FinderButton(
                            stringResource(if (verification != null) R.string.login_verify_submit else R.string.login_submit),
                            ::signIn,
                            Modifier.fillMaxWidth(),
                            enabled = canSubmit,
                            busyLabel = if (busy) stringResource(R.string.login_submit) else null
                        )
                    }
                }
            }
        }
    }
}
