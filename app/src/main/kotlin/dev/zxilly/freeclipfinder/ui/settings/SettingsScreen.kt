@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.zxilly.freeclipfinder.ui.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
    var refreshSheet by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    var scanningQr by remember { mutableStateOf(false) }
    val cameraPermission = rememberRuntimePermissions(arrayOf(Manifest.permission.CAMERA))
    val busy = state is UiState.Loading || ui.login is UiState.Loading || keyTransfer is UiState.Loading
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val scheme = MaterialTheme.colorScheme
    val refreshLabel = if (ui.refresh == 0) {
        stringResource(R.string.settings_refresh_off)
    } else {
        pluralStringResource(R.plurals.settings_refresh_preset, ui.refresh, ui.refresh)
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            Column {
                LargeFlexibleTopAppBar(
                    title = {
                        Text(
                            stringResource(R.string.settings_title),
                            style = if (scroll.state.collapsedFraction > 0.8f) {
                                MaterialTheme.typography.titleLargeEmphasized
                            } else {
                                MaterialTheme.typography.headlineLargeEmphasized
                            }
                        )
                    },
                    navigationIcon = { IconButton(onClick = back) { FinderIcon(R.drawable.finder_back, stringResource(R.string.back)) } },
                    scrollBehavior = scroll,
                    colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = scheme.surface.copy(alpha = 0.90f))
                )
                if (scroll.state.overlappedFraction > 0.01f) {
                    HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.5f))
                }
            }
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Panel {
                SectionHeading(R.string.settings_appearance)
                SettingLabel(R.string.settings_theme)
                FinderChoices(ThemeMode.entries, preferences.theme, { mode ->
                    stringResource(
                        when (mode) {
                            ThemeMode.SYSTEM -> R.string.settings_system
                            ThemeMode.LIGHT -> R.string.settings_light
                            ThemeMode.DARK -> R.string.settings_dark
                        }
                    )
                }, preferences::changeTheme)
                SectionDivider()
                SettingLabel(R.string.settings_language)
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
                val ringLabel = stringResource(R.string.settings_ring_safety)
                SettingsRow(title = ringLabel) {
                    Switch(
                        checked = preferences.confirmRing,
                        onCheckedChange = preferences::changeConfirmation,
                        modifier = Modifier.semantics { contentDescription = ringLabel }
                    )
                }
                SectionDivider()
                SettingsRow(
                    title = stringResource(R.string.settings_refresh_title),
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(enabled = !busy) { refreshSheet = true }
                        .padding(vertical = 2.dp)
                ) {
                    StatusPill(
                        label = refreshLabel,
                        background = scheme.secondaryContainer,
                        foreground = scheme.onSecondaryContainer
                    )
                }
                SectionDivider()
                SettingLabel(R.string.settings_map)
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
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FinderButton(
                        label = stringResource(R.string.settings_key_export),
                        onClick = model::exportPairingKeys,
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                        tonal = true,
                        height = 46.dp
                    )
                    FinderButton(
                        label = stringResource(R.string.settings_key_import),
                        onClick = { cameraPermission.request { scanningQr = true } },
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                        height = 46.dp
                    )
                }
                if (cameraPermission.denied) {
                    ErrorBanner(stringResource(R.string.key_scan_camera_permission_denied))
                }
                when (val transfer = keyTransfer) {
                    is UiState.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())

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
                PermissionRow(R.string.settings_nearby_permission, GattClient.permissions().toList())
                if (Build.VERSION.SDK_INT >= 33) {
                    SectionDivider()
                    PermissionRow(R.string.settings_notify_permission, listOf(Manifest.permission.POST_NOTIFICATIONS))
                }
            }

            Panel {
                SectionHeading(R.string.settings_account_about)
                val accountSubtitle = if (ui.account.isNotBlank()) {
                    val local = ui.account.substringBefore('@')
                    val masked = local.take(1) + "•••" + if ('@' in ui.account) "@" + ui.account.substringAfter('@') else local.takeLast(2)
                    stringResource(R.string.settings_account, masked)
                } else {
                    null
                }
                val sessionText = if (ui.signedIn == true) {
                    stringResource(R.string.session_remaining, (ui.remaining + 3_599_999) / 3_600_000)
                } else {
                    stringResource(R.string.session_inactive)
                }
                SettingsRow(
                    title = accountSubtitle ?: stringResource(R.string.settings_session),
                    subtitle = sessionText
                ) {
                    StatusPill(
                        label = stringResource(if (ui.signedIn == true) R.string.settings_session_active else R.string.session_inactive),
                        background = if (ui.signedIn == true) scheme.tertiaryContainer else scheme.surfaceContainerHighest,
                        foreground = if (ui.signedIn == true) scheme.onTertiaryContainer else scheme.onSurfaceVariant
                    )
                }
                if (ui.login is UiState.Error) FinderFeedback(ui.login, R.string.settings_saved)
                SectionDivider()
                SettingsRow(title = stringResource(R.string.settings_version_label)) {
                    Text(
                        BuildConfig.VERSION_NAME,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant
                    )
                }
                if (ui.signedIn == true) {
                    Spacer(Modifier.height(2.dp))
                    OutlinedButton(
                        onClick = { logout = true },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.error),
                        border = BorderStroke(1.dp, scheme.error.copy(alpha = 0.5f))
                    ) {
                        Text(stringResource(R.string.settings_logout), style = MaterialTheme.typography.labelLargeEmphasized)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (refreshSheet) {
        var refresh by remember(ui.refresh) { mutableStateOf(ui.refresh.toString()) }
        val interval = refresh.trim().toIntOrNull()?.takeIf { it >= 0 }
        ModalBottomSheet(
            onDismissRequest = { refreshSheet = false },
            sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(stringResource(R.string.refresh_interval), style = MaterialTheme.typography.titleLargeEmphasized)
                for (minutes in listOf(0, 5, 15, 30, 60)) {
                    val selected = ui.refresh == minutes
                    val optionText = if (minutes == 0) {
                        stringResource(R.string.settings_refresh_off)
                    } else {
                        pluralStringResource(R.plurals.settings_refresh_preset, minutes, minutes)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .clickable {
                                model.saveRefresh(minutes)
                                refreshSheet = false
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            optionText,
                            style = if (selected) MaterialTheme.typography.titleSmallEmphasized else MaterialTheme.typography.bodyLarge,
                            color = if (selected) scheme.primary else scheme.onSurface
                        )
                        if (selected) {
                            FinderIcon(R.drawable.finder_check, tint = scheme.primary)
                        }
                    }
                }
                SectionDivider()
                OutlinedTextField(
                    value = refresh,
                    isError = interval == null,
                    supportingText = if (interval == null) {
                        { Text(stringResource(R.string.error_refresh_input)) }
                    } else {
                        null
                    },
                    onValueChange = { refresh = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.settings_refresh_custom)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = MaterialTheme.shapes.medium
                )
                FinderButton(
                    label = stringResource(R.string.refresh_save),
                    enabled = interval != null && !busy,
                    onClick = {
                        model.saveRefresh(interval)
                        refreshSheet = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                    height = 50.dp
                )
                Spacer(Modifier.height(8.dp))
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
    Text(
        stringResource(label),
        style = MaterialTheme.typography.titleSmallEmphasized,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun SettingLabel(label: Int) {
    Text(
        stringResource(label),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface
    )
}

@Composable
private fun SectionDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
}

@Composable
private fun SettingsRow(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing()
    }
}

@Composable
private fun PermissionRow(label: Int, permissions: List<String>) {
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
    SettingsRow(title = stringResource(label)) {
        if (granted) {
            StatusPill(stringResource(R.string.settings_permission_on), colors.tertiaryContainer, colors.onTertiaryContainer)
        } else {
            FinderButton(
                label = stringResource(R.string.settings_permission_open),
                onClick = {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, ("package:" + context.packageName).toUri()))
                },
                tonal = true,
                height = 38.dp
            )
        }
    }
}
