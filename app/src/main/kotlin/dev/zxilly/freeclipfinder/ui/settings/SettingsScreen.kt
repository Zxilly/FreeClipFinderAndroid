@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.zxilly.freeclipfinder.ui.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zxilly.freeclipfinder.BuildConfig
import dev.zxilly.freeclipfinder.R
import dev.zxilly.freeclipfinder.ble.GattClient
import dev.zxilly.freeclipfinder.model.UiState
import dev.zxilly.freeclipfinder.ui.components.ErrorBanner
import dev.zxilly.freeclipfinder.ui.components.FinderButton
import dev.zxilly.freeclipfinder.ui.components.FinderChoices
import dev.zxilly.freeclipfinder.ui.components.FinderFeedback
import dev.zxilly.freeclipfinder.ui.components.FinderIcon
import dev.zxilly.freeclipfinder.ui.components.Panel
import dev.zxilly.freeclipfinder.ui.components.SecretField
import dev.zxilly.freeclipfinder.ui.components.StatusPill
import dev.zxilly.freeclipfinder.ui.components.errorText
import dev.zxilly.freeclipfinder.ui.components.rememberRuntimePermissions
import dev.zxilly.freeclipfinder.ui.theme.LocalUiPreferences
import dev.zxilly.freeclipfinder.ui.theme.MapApp
import dev.zxilly.freeclipfinder.ui.theme.ThemeMode
import dev.zxilly.freeclipfinder.ui.theme.UiLanguage

@Composable
fun SettingsScreen(model: SettingsViewModel, back: () -> Unit) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val state by model.preferences.collectAsStateWithLifecycle()
    val keyExport by model.keyExport.collectAsStateWithLifecycle()
    val keyTransfer by model.keyTransfer.collectAsStateWithLifecycle()
    val preferences = LocalUiPreferences.current
    var token by remember { mutableStateOf("") }
    var refresh by remember(ui.refresh) { mutableStateOf(ui.refresh.toString()) }
    var refreshSheet by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    var scanningQr by remember { mutableStateOf(false) }
    val cameraPermission = rememberRuntimePermissions(arrayOf(Manifest.permission.CAMERA))
    val busy = state is UiState.Loading || ui.login is UiState.Loading || keyTransfer is UiState.Loading
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val scheme = MaterialTheme.colorScheme
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            Column {
                LargeFlexibleTopAppBar(
                    title = {
                        Text(
                            stringResource(R.string.settings_title),
                            style =
                                if (scroll.state.collapsedFraction > 0.8f) MaterialTheme.typography.titleLargeEmphasized else MaterialTheme.typography.headlineLargeEmphasized
                        )
                    },
                    navigationIcon = { IconButton(onClick = back) { FinderIcon(R.drawable.finder_back, stringResource(R.string.back)) } },
                    scrollBehavior = scroll,
                    colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = scheme.surface.copy(alpha = 0.90f))
                )
                if (scroll.state.overlappedFraction > 0.01f) HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Panel {
                SectionHeading(R.string.settings_appearance)
                Text(stringResource(R.string.settings_theme), style = MaterialTheme.typography.titleMedium)
                FinderChoices(ThemeMode.entries, preferences.theme, { mode ->
                    stringResource(
                        when (mode) {
                            ThemeMode.SYSTEM -> R.string.settings_system
                            ThemeMode.LIGHT -> R.string.settings_light
                            ThemeMode.DARK -> R.string.settings_dark
                        }
                    )
                }, preferences::changeTheme)
                Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.titleMedium)
                FinderChoices(UiLanguage.entries, preferences.language, { language ->
                    stringResource(
                        when (language) {
                            UiLanguage.SYSTEM -> R.string.settings_system
                            UiLanguage.CHINESE -> R.string.settings_chinese
                            UiLanguage.ENGLISH -> R.string.settings_english
                        }
                    )
                }, preferences::changeLanguage)
            }
            Panel {
                SectionHeading(R.string.settings_finding)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val label = stringResource(R.string.settings_ring_safety)
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Switch(
                        preferences.confirmRing,
                        preferences::changeConfirmation,
                        modifier = Modifier.then(
                            Modifier.semantics { contentDescription = label }
                        )
                    )
                }
                OutlinedButton(onClick = { refreshSheet = true }, enabled = !busy) {
                    Text(stringResource(R.string.refresh_interval))
                }
                Text(
                    if (ui.refresh == 0) stringResource(R.string.settings_refresh_off) else pluralStringResource(R.plurals.settings_refresh_preset, ui.refresh, ui.refresh),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
                Text(stringResource(R.string.settings_map), style = MaterialTheme.typography.titleMedium)
                FinderChoices(MapApp.entries, preferences.map, { app ->
                    stringResource(
                        when (app) {
                            MapApp.SYSTEM -> R.string.settings_system
                            MapApp.AMAP -> R.string.settings_amap
                            MapApp.GOOGLE -> R.string.settings_google_maps
                        }
                    )
                }, preferences::changeMap)
                FinderFeedback(state, R.string.settings_saved)
            }
            Panel {
                SectionHeading(R.string.settings_key_transfer)
                Text(
                    stringResource(R.string.settings_key_transfer_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FinderButton(
                        stringResource(R.string.settings_key_export),
                        onClick = model::exportPairingKeys,
                        enabled = !busy,
                        tonal = true,
                        height = 44.dp
                    )
                    FinderButton(
                        stringResource(R.string.settings_key_import),
                        onClick = { cameraPermission.request { scanningQr = true } },
                        enabled = !busy,
                        height = 44.dp
                    )
                }
                if (cameraPermission.denied) {
                    ErrorBanner(stringResource(R.string.key_scan_camera_permission_denied))
                }
                when (val transfer = keyTransfer) {
                    is UiState.Loading -> androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())

                    is UiState.Error -> ErrorBanner(errorText(transfer.error.code, transfer.error.problem.name, transfer.error.detail))

                    is UiState.Data -> Text(
                        stringResource(R.string.settings_key_import_done, transfer.value.deviceCount, transfer.value.keyCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.primary
                    )

                    UiState.Idle -> {}
                }
            }
            Panel {
                SectionHeading(R.string.settings_permissions)
                PermissionStatus(R.string.settings_nearby_permission, GattClient.permissions().toList())
                if (Build.VERSION.SDK_INT >= 33) PermissionStatus(R.string.settings_notify_permission, listOf(Manifest.permission.POST_NOTIFICATIONS))
            }
            Panel {
                SectionHeading(R.string.settings_account_about)
                Text(stringResource(R.string.settings_session), style = MaterialTheme.typography.titleMedium)
                if (ui.account.isNotBlank()) {
                    val local = ui.account.substringBefore('@')
                    val masked = local.take(1) + "•••" + if ('@' in ui.account) "@" + ui.account.substringAfter('@') else local.takeLast(2)
                    Text(stringResource(R.string.settings_account, masked))
                }
                Text(
                    if (ui.signedIn == true) {
                        stringResource(R.string.session_remaining, (ui.remaining + 3_599_999) / 3_600_000)
                    } else {
                        stringResource(R.string.session_inactive)
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                FinderFeedback(ui.login, R.string.settings_saved)
                HorizontalDivider()
                Text(stringResource(R.string.settings_advanced), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (ui.hasToken) R.string.token_saved else R.string.token_missing))
                SecretField(token, { token = it }, R.string.token_label, !busy)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        model.saveToken(token)
                        token = ""
                    }, enabled = !busy && token.isNotBlank()) { Text(stringResource(R.string.save)) }
                    if (ui.hasToken) OutlinedButton(onClick = { model.saveToken("") }, enabled = !busy) { Text(stringResource(R.string.token_clear)) }
                }
                Text(stringResource(R.string.fingerprint_device))
                SelectionContainer { Text(ui.deviceId ?: stringResource(R.string.unknown), style = MaterialTheme.typography.bodySmall) }
                OutlinedButton(onClick = model::resetFingerprint, enabled = !busy && ui.deviceId != null) { Text(stringResource(R.string.fingerprint_reset)) }
                Text(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                if (ui.signedIn == true) {
                    OutlinedButton(
                        onClick = { logout = true },
                        enabled = !busy,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.error),
                        border = androidx.compose.foundation.BorderStroke(1.dp, scheme.error.copy(alpha = 0.5f))
                    ) {
                        Text(stringResource(R.string.settings_logout))
                    }
                }
            }
        }
    }
    if (refreshSheet) {
        ModalBottomSheet(onDismissRequest = { refreshSheet = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.refresh_interval), style = MaterialTheme.typography.titleLarge)
                for (minutes in listOf(0, 5, 15, 30, 60)) {
                    TextButton(onClick = {
                        model.saveRefresh(minutes)
                        refreshSheet = false
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (minutes == 0) stringResource(R.string.settings_refresh_off) else pluralStringResource(R.plurals.settings_refresh_preset, minutes, minutes))
                    }
                }
                OutlinedTextField(
                    refresh,
                    { refresh = it },
                    Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.settings_refresh_custom)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = MaterialTheme.shapes.medium
                )
                FinderButton(stringResource(R.string.refresh_save), {
                    model.saveRefresh(refresh.toIntOrNull())
                    refreshSheet = false
                }, Modifier.fillMaxWidth())
            }
        }
    }
    if (logout) {
        AlertDialog(
            onDismissRequest = { logout = false },
            title = { Text(stringResource(R.string.settings_logout_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    logout = false
                    model.logout()
                }) { Text(stringResource(R.string.settings_logout), color = scheme.error) }
            },
            dismissButton = { TextButton(onClick = { logout = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    keyExport?.let { export ->
        PairingKeyExportDialog(export = export, onDismiss = model::dismissKeyExport)
    }
    if (scanningQr) {
        PairingKeyScannerDialog(
            onScanned = { payload ->
                scanningQr = false
                model.importPairingKeys(payload)
            },
            onDismiss = { scanningQr = false }
        )
    }
}

@Composable
private fun SectionHeading(label: Int) {
    Text(stringResource(label), style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun PermissionStatus(label: Int, permissions: List<String>) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val colors = MaterialTheme.colorScheme
    var generation by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) generation++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val granted = remember(context, permissions, generation) {
        permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(label), style = MaterialTheme.typography.titleMedium, modifier = Modifier.align(Alignment.CenterVertically))
        if (granted) {
            StatusPill(stringResource(R.string.settings_permission_on), colors.tertiaryContainer, colors.onTertiaryContainer)
        } else {
            FinderButton(stringResource(R.string.settings_permission_open), {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, ("package:" + context.packageName).toUri()))
            }, tonal = true, height = 40.dp)
        }
    }
}
