@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.zxilly.freeclipfinder.ui.bind

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zxilly.freeclipfinder.R
import dev.zxilly.freeclipfinder.ble.BindingState
import dev.zxilly.freeclipfinder.ble.BindingStep
import dev.zxilly.freeclipfinder.ble.BondedAudioDevice
import dev.zxilly.freeclipfinder.ble.Earbud
import dev.zxilly.freeclipfinder.ble.GattClient
import dev.zxilly.freeclipfinder.ble.OfflineFindSnapshot
import dev.zxilly.freeclipfinder.ble.Preflight
import dev.zxilly.freeclipfinder.ble.R as BleStrings
import dev.zxilly.freeclipfinder.ble.preflight
import dev.zxilly.freeclipfinder.model.UiState
import dev.zxilly.freeclipfinder.model.asProtocol
import dev.zxilly.freeclipfinder.ui.components.ErrorBanner
import dev.zxilly.freeclipfinder.ui.components.FinderButton
import dev.zxilly.freeclipfinder.ui.components.FinderFeedback
import dev.zxilly.freeclipfinder.ui.components.FinderIcon
import dev.zxilly.freeclipfinder.ui.components.FinderLoading
import dev.zxilly.freeclipfinder.ui.components.Page
import dev.zxilly.freeclipfinder.ui.components.Panel
import dev.zxilly.freeclipfinder.ui.components.StatusPill
import dev.zxilly.freeclipfinder.ui.components.errorText
import dev.zxilly.freeclipfinder.ui.components.rememberRuntimePermissions
import dev.zxilly.freeclipfinder.ui.devices.PendingBatteryTriad
import dev.zxilly.freeclipfinder.ui.theme.AcousticCircle
import dev.zxilly.freeclipfinder.ui.theme.LocalReducedMotion
import dev.zxilly.freeclipfinder.ui.theme.acousticGlow

@Composable
fun BindScreen(model: BindViewModel, back: () -> Unit) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val binding by model.bindingState.collectAsStateWithLifecycle()
    val permission = rememberRuntimePermissions(remember { GattClient.permissions() })
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val activity = LocalActivity.current
    val readiness = rememberBluetoothReadiness(model)
    val reduced = LocalReducedMotion.current
    val motion = MaterialTheme.motionScheme
    var selectedAddress by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedName by rememberSaveable { mutableStateOf("") }
    val selected = selectedAddress?.let { Earbud(it, selectedName, 0) }
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (bluetoothReadiness(context) == BluetoothReadiness.READY) model.scan()
    }
    val pairingSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // On the first visit the user can pair in Settings before ever pressing Scan.
        if (bluetoothReadiness(context) == BluetoothReadiness.PERMISSION) {
            permission.request { model.refreshBonded() }
        }
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Notification permission is optional. The Bluetooth grants are required.
        if (bluetoothReadiness(context) == BluetoothReadiness.READY) {
            selectedAddress?.let { model.bind(Earbud(it, selectedName, 0)) }
        }
    }
    fun connect(earbud: Earbud) {
        selectedAddress = earbud.address
        selectedName = earbud.name
        permission.request {
            model.stopScan()
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                model.bind(earbud)
            }
        }
    }
    fun scan() = permission.request {
        when (bluetoothReadiness(context)) {
            BluetoothReadiness.READY -> model.scan()
            BluetoothReadiness.OFF -> bluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            BluetoothReadiness.LOCATION -> bluetooth.launch(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            else -> Unit
        }
    }

    val current = binding
    val step = when (current) {
        BindingState.Idle -> 1
        is BindingState.Running, is BindingState.Failed -> 2
        is BindingState.Complete -> 3
    }
    val running = current is BindingState.Running
    val scanning = ui.scan is UiState.Loading
    val inspecting = ui.sppStatus is UiState.Loading
    val denied = permission.denied && readiness == BluetoothReadiness.PERMISSION
    DisposableEffect(model, activity) {
        onDispose {
            if (activity?.isChangingConfigurations != true) {
                model.clearDiscovery()
                model.dismissResult()
            }
        }
    }
    Page(
        stringResource(BleStrings.string.bind_title),
        back,
        action = {
            StatusPill(
                label = stringResource(R.string.bind_step, step),
                background = colors.surfaceContainerHigh,
                foreground = colors.onSurfaceVariant,
                modifier = Modifier.padding(end = 16.dp)
            )
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ScanHeader(step, scanning, running, current is BindingState.Failed)
            AnimatedContent(
                targetState = step,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = {
                    if (reduced) {
                        fadeIn(snap()) togetherWith fadeOut(snap())
                    } else {
                        (slideInHorizontally(motion.defaultSpatialSpec()) { it / 12 } + fadeIn(motion.fastEffectsSpec())) togetherWith
                            fadeOut(motion.fastEffectsSpec())
                    }
                },
                label = "binding phase"
            ) { displayed ->
                when (displayed) {
                    1 -> LazyColumn(contentPadding = PaddingValues(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (readiness != BluetoothReadiness.UNSUPPORTED && hasBindingLimit(Build.VERSION.SDK_INT)) {
                            item(key = "binding-limit") { BindingLimitNotice() }
                        }
                        if (denied || readiness !in listOf(BluetoothReadiness.PERMISSION, BluetoothReadiness.READY)) {
                            item {
                                val message = when (readiness) {
                                    BluetoothReadiness.UNSUPPORTED -> R.string.bind_no_ble
                                    BluetoothReadiness.OFF -> R.string.bind_bluetooth_off
                                    BluetoothReadiness.LOCATION -> R.string.bind_needs_location
                                    else -> R.string.permission_ble
                                }
                                ErrorBanner(stringResource(message))
                            }
                            if (denied) {
                                item {
                                    OutlinedButton(
                                        onClick = {
                                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text(stringResource(R.string.bind_open_permissions)) }
                                }
                            }
                        } else {
                            if (ui.offerPairingHelp()) {
                                item(key = "pairing-help") {
                                    PairingHelp(ui.scan is UiState.Data && ui.earbuds.isEmpty()) {
                                        pairingSettings.launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                                        model.clearDiscovery()
                                    }
                                }
                            }
                            if (ui.earbuds.isNotEmpty()) {
                                item {
                                    Text(stringResource(R.string.bind_found, ui.earbuds.size), style = MaterialTheme.typography.titleSmallEmphasized)
                                }
                                itemsIndexed(ui.earbuds, key = { _, earbud -> earbud.address }) { index, earbud ->
                                    ScanResult(earbud, index == 0 && earbud.namedFreeClip, enabled = !inspecting) { connect(earbud) }
                                }
                            }
                            if (ui.bonded.isNotEmpty()) {
                                item {
                                    BondedAudioPanel(
                                        devices = ui.bonded,
                                        snapshot = ui.snapshot,
                                        sppStatus = ui.sppStatus,
                                        onInspect = { dev -> permission.request { model.inspectBonded(dev) } },
                                        onEnableSwitch = { dev -> permission.request { model.inspectBonded(dev, enableSwitch = true) } },
                                        onActivate = { mac, name -> connect(Earbud(mac, name, 0)) }
                                    )
                                }
                            }
                            if (ui.scan is UiState.Error) {
                                item { FinderFeedback(ui.scan, showLoading = false) }
                            }
                        }
                    }

                    2 -> {
                        val activeStep = when (current) {
                            is BindingState.Running -> current.step
                            is BindingState.Failed -> current.step
                            else -> BindingStep.CONNECT
                        }
                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Panel {
                                Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                    if (running && !reduced) CircularWavyProgressIndicator(Modifier.size(96.dp))
                                    Box(Modifier.size(68.dp).background(colors.primaryContainer, AcousticCircle), contentAlignment = Alignment.Center) {
                                        FinderIcon(R.drawable.finder_bluetooth, modifier = Modifier.size(30.dp), tint = colors.onPrimaryContainer)
                                    }
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    for (value in BindingStep.entries) {
                                        val completed = value.ordinal < activeStep.ordinal
                                        val active = value == activeStep
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }
                                        ) {
                                            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                                                when {
                                                    completed -> FinderIcon(R.drawable.finder_check, modifier = Modifier.size(20.dp), tint = colors.tertiary)

                                                    active -> Box(Modifier.size(10.dp).background(colors.primary, CircleShape))

                                                    else -> Box(
                                                        Modifier.size(8.dp).border(1.5.dp, colors.outlineVariant, CircleShape)
                                                    )
                                                }
                                            }
                                            Text(
                                                stringResource(stepLabel(value)),
                                                style = if (active) MaterialTheme.typography.titleSmallEmphasized else MaterialTheme.typography.bodyMedium,
                                                color = when {
                                                    active -> colors.primary
                                                    completed -> colors.onSurface
                                                    else -> colors.onSurfaceVariant
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                            if (current is BindingState.Failed) {
                                val error = asProtocol(current.error)
                                val transferFailed = isBindingTransferFailure(current.step, error.code)
                                val message = when {
                                    error.code == "BLE_MTU" -> stringResource(R.string.error_code, stringResource(R.string.bind_mtu_error), error.code)
                                    transferFailed -> stringResource(R.string.error_code, stringResource(R.string.bind_transfer_error), error.code)
                                    else -> errorText(error.code, error.problem.name, error.detail)
                                }
                                ErrorBanner(message, urgent = true)
                                if (transferFailed && hasBindingLimit(Build.VERSION.SDK_INT)) {
                                    BindingLimitNotice()
                                } else if (current.step == BindingStep.CONNECT && error.code.startsWith("GATT_")) {
                                    Text(
                                        stringResource(R.string.bind_reconnect_help),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    3 -> if (current is BindingState.Complete) {
                        Panel(color = colors.tertiaryContainer) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                FinderIcon(R.drawable.finder_check, tint = colors.onTertiaryContainer)
                                Text(
                                    stringResource(R.string.bind_success, current.name),
                                    style = MaterialTheme.typography.titleLargeEmphasized,
                                    color = colors.onTertiaryContainer,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                            Text(
                                stringResource(R.string.devices_sync_wait),
                                color = colors.onTertiaryContainer.copy(alpha = 0.85f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            PendingBatteryTriad()
                        }
                    }
                }
            }
            when (current) {
                is BindingState.Complete -> FinderButton(
                    stringResource(R.string.bind_finish_devices),
                    {
                        model.dismissResult()
                        back()
                    },
                    Modifier.fillMaxWidth(),
                    height = 52.dp
                )

                is BindingState.Running -> OutlinedButton(
                    onClick = model::cancelBinding,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    shape = CircleShape
                ) {
                    Text(stringResource(R.string.bind_cancel_connection), style = MaterialTheme.typography.labelLargeEmphasized)
                }

                is BindingState.Failed -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (selected != null && readiness == BluetoothReadiness.READY) {
                        FinderButton(
                            stringResource(R.string.bind_retry),
                            { connect(selected) },
                            Modifier.weight(1f),
                            tonal = current.step == BindingStep.CONNECT,
                            height = 52.dp
                        )
                    }
                    FinderButton(
                        stringResource(R.string.bind_scan_retry),
                        {
                            model.dismissResult()
                            scan()
                        },
                        Modifier.weight(1f),
                        tonal = current.step != BindingStep.CONNECT,
                        height = 52.dp
                    )
                }

                BindingState.Idle -> {
                    val action = when {
                        scanning -> R.string.bind_stop_scan
                        inspecting -> R.string.bind_stop_check
                        readiness == BluetoothReadiness.OFF -> R.string.bind_turn_bluetooth_on
                        readiness == BluetoothReadiness.LOCATION -> R.string.bind_location_settings
                        ui.scan !is UiState.Idle || ui.earbuds.isNotEmpty() -> R.string.bind_scan_retry
                        else -> R.string.bind_scan
                    }
                    FinderButton(
                        stringResource(action),
                        {
                            when {
                                scanning -> model.stopScan()
                                inspecting -> model.cancelInspection()
                                else -> scan()
                            }
                        },
                        Modifier.fillMaxWidth(),
                        tonal = scanning || inspecting,
                        enabled = readiness != BluetoothReadiness.UNSUPPORTED,
                        height = 52.dp
                    )
                }
            }
        }
    }
}

@Composable
private fun BindingLimitNotice() {
    val colors = MaterialTheme.colorScheme
    Panel(color = colors.tertiaryContainer) {
        Text(stringResource(R.string.bind_limit_title), style = MaterialTheme.typography.titleSmallEmphasized, color = colors.onTertiaryContainer)
        Text(stringResource(R.string.bind_limit_help), style = MaterialTheme.typography.bodyMedium, color = colors.onTertiaryContainer)
    }
}

@Composable
private fun PairingHelp(emptyScan: Boolean, openSettings: () -> Unit) {
    var settingsAvailable by remember { mutableStateOf(true) }
    Panel {
        Text(
            stringResource(if (emptyScan) R.string.bind_empty else R.string.bind_idle_hint),
            style = MaterialTheme.typography.titleSmallEmphasized
        )
        Text(stringResource(R.string.bind_empty_help), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.bind_after_pairing), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (settingsAvailable) {
            OutlinedButton(
                onClick = {
                    try {
                        openSettings()
                    } catch (_: ActivityNotFoundException) {
                        settingsAvailable = false
                    }
                }
            ) { Text(stringResource(R.string.bind_open_bluetooth)) }
        }
    }
}

@Composable
private fun ScanHeader(step: Int, scanning: Boolean, connecting: Boolean, failed: Boolean) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val reduced = LocalReducedMotion.current
    val active = scanning || connecting
    val fill by animateFloatAsState(
        when (step) {
            1 -> 0.33f
            2 -> 0.67f
            else -> 1f
        },
        if (reduced) snap() else motion.slowSpatialSpec(),
        label = "pairing steps"
    )
    val amplitude by animateFloatAsState(if (active && !reduced) 1f else 0f, if (reduced) snap() else motion.defaultEffectsSpec(), label = "radar wave")
    val stroke = Stroke(with(LocalDensity.current) { 4.dp.toPx() })
    val tint = if (step == 3) colors.onTertiaryContainer else colors.onSurface
    val glow = if (active) Modifier.acousticGlow(160.dp, colors.primary.copy(alpha = 0.12f), colors.tertiary.copy(alpha = 0.08f)) else Modifier
    Panel(color = if (step == 3) colors.tertiaryContainer else colors.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().then(glow), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (active) Box(Modifier.fillMaxWidth().height(2.dp).background(Brush.horizontalGradient(listOf(colors.primary, colors.tertiary))))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(44.dp).background(colors.primaryContainer, AcousticCircle), contentAlignment = Alignment.Center) {
                    FinderIcon(R.drawable.finder_bluetooth, tint = colors.onPrimaryContainer)
                }
                Text(
                    stringResource(
                        when (step) {
                            1 -> R.string.bind_open_case
                            2 -> if (failed) R.string.bind_failed_heading else R.string.bind_running_heading
                            else -> R.string.bind_complete
                        }
                    ),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = tint
                )
                if (active) FinderLoading(stringResource(if (scanning) R.string.bind_scanning else R.string.loading))
            }
            LinearWavyProgressIndicator(
                progress = { fill.coerceIn(0f, 1f) },
                Modifier.fillMaxWidth().height(8.dp),
                color = if (step == 3) colors.tertiary else colors.primary,
                trackColor = colors.surfaceContainerHighest,
                stroke = stroke,
                trackStroke = stroke,
                amplitude = { amplitude.coerceIn(0f, 1f) },
                waveSpeed = if (active && !reduced) 16.dp else 0.dp
            )
        }
    }
}

@Composable
private fun BondedAudioPanel(
    devices: List<BondedAudioDevice>,
    snapshot: OfflineFindSnapshot?,
    sppStatus: UiState<Unit>,
    onInspect: (BondedAudioDevice) -> Unit,
    onEnableSwitch: (BondedAudioDevice) -> Unit,
    onActivate: (String, String) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Panel(color = scheme.surfaceContainerHigh) {
        Text(
            stringResource(R.string.bind_bonded_title),
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = scheme.primary
        )
        Text(
            stringResource(R.string.bind_bonded_help),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant
        )
        FinderFeedback(sppStatus, showLoading = true)
        if (sppStatus is UiState.Error) {
            Text(stringResource(R.string.bind_check_failed), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        devices.forEachIndexed { index, device ->
            if (index > 0) HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
            val current = snapshot?.takeIf { it.btMac == device.address }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        device.name,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(maskMac(device.address), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                FinderButton(
                    label = stringResource(if (current == null) R.string.bind_spp_inspect else R.string.refresh),
                    onClick = { onInspect(device) },
                    tonal = true,
                    enabled = sppStatus !is UiState.Loading,
                    height = 40.dp
                )
            }
            if (current != null) {
                val info = current.info
                val fnMac = info.findNetworkMac
                val sw = current.switchState
                val next = current.preflight()
                HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.35f))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetaRow(stringResource(R.string.bind_spp_ready_label)) {
                        StatusPill(
                            label = stringResource(if (info.isReady) R.string.bind_spp_ready_ok else R.string.bind_spp_ready_wait),
                            background = if (info.isReady) scheme.tertiaryContainer else scheme.errorContainer,
                            foreground = if (info.isReady) scheme.onTertiaryContainer else scheme.onErrorContainer
                        )
                    }
                    MetaRow(stringResource(R.string.bind_spp_mac_label)) {
                        Text(
                            if (fnMac.isBlank()) stringResource(R.string.unknown) else maskMac(fnMac),
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = scheme.onSurface
                        )
                    }
                    MetaRow(stringResource(R.string.bind_spp_activation_label)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            PartChip(stringResource(R.string.battery_left), info.leftActivated)
                            PartChip(stringResource(R.string.battery_right), info.rightActivated)
                            PartChip(stringResource(R.string.battery_case), info.boxActivated)
                        }
                    }
                    if (sw != null) {
                        MetaRow(stringResource(R.string.bind_spp_switch_label)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PartChip(stringResource(R.string.battery_left), sw.leftEnabled)
                                PartChip(stringResource(R.string.battery_right), sw.rightEnabled)
                                PartChip(stringResource(R.string.battery_case), sw.boxEnabled)
                            }
                        }
                    }
                    if (info.boxVersion.isNotBlank()) {
                        MetaRow(stringResource(R.string.bind_spp_firmware_label)) {
                            Text(info.boxVersion, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                        }
                    }
                }
                if (next == Preflight.OPEN_CASE || next == Preflight.REFRESH) {
                    Text(
                        stringResource(if (next == Preflight.OPEN_CASE) R.string.bind_case_help else R.string.bind_address_help),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant
                    )
                } else {
                    FinderButton(
                        label = stringResource(if (next == Preflight.TURN_ON) R.string.bind_enable_offline else R.string.bind_spp_activate),
                        onClick = {
                            if (next == Preflight.TURN_ON) onEnableSwitch(device) else onActivate(fnMac, device.name)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = sppStatus !is UiState.Loading,
                        height = 44.dp
                    )
                }
            }
        }
    }
}

@Composable
private fun MetaRow(label: String, trailing: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        trailing()
    }
}

@Composable
private fun PartChip(label: String, active: Boolean) {
    val scheme = MaterialTheme.colorScheme
    StatusPill(
        label = label,
        background = if (active) scheme.tertiaryContainer else scheme.surfaceContainerHighest,
        foreground = if (active) scheme.onTertiaryContainer else scheme.onSurfaceVariant
    )
}

@Composable
private fun ScanResult(earbud: Earbud, first: Boolean, enabled: Boolean, connect: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val border = if (first) Modifier.border(1.dp, scheme.tertiary.copy(alpha = 0.45f), MaterialTheme.shapes.large) else Modifier
    Panel(border, if (first) scheme.surfaceContainerHigh else scheme.surfaceContainerLow) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                earbud.name,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMediumEmphasized,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (first) {
                StatusPill(stringResource(R.string.bind_match), scheme.tertiaryContainer, scheme.onTertiaryContainer)
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(maskMac(earbud.address), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FinderIcon(R.drawable.finder_signal, modifier = Modifier.size(16.dp), tint = scheme.secondary)
                    Text(stringResource(R.string.bind_rssi, earbud.rssi), style = MaterialTheme.typography.labelMediumEmphasized)
                }
            }
            FinderButton(stringResource(BleStrings.string.bind_connect), connect, enabled = enabled, tonal = !first, height = 40.dp)
        }
    }
}

private fun maskMac(address: String): String = address.split(':').mapIndexed { index, part -> if (index in 2..3) "**" else part }.joinToString(":")

private fun stepLabel(step: BindingStep): Int = when (step) {
    BindingStep.CONNECT -> BleStrings.string.bind_connect
    BindingStep.C0 -> R.string.bind_read_device
    BindingStep.REGISTER -> R.string.bind_register
    BindingStep.KEY_ROLL -> R.string.bind_key_roll
    BindingStep.COMPLETE -> R.string.bind_complete
}
