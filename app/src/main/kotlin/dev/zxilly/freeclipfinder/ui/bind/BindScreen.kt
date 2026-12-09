@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.zxilly.freeclipfinder.ui.bind

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import dev.zxilly.freeclipfinder.ble.R as BleStrings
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
    val manager = context.getSystemService(BluetoothManager::class.java)
    val reduced = LocalReducedMotion.current
    val motion = MaterialTheme.motionScheme
    var pending by remember { mutableStateOf<Earbud?>(null) }
    var selected by remember { mutableStateOf<Earbud?>(null) }
    var bluetoothOff by remember { mutableStateOf(false) }
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        bluetoothOff = !runCatching { manager?.adapter?.isEnabled == true }.getOrDefault(false)
        if (!bluetoothOff) permission.request(model::scan)
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pending?.let(model::bind)
        pending = null
    }
    fun connect(earbud: Earbud) {
        selected = earbud
        permission.request {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                pending = earbud
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                model.bind(earbud)
            }
        }
    }
    fun scan() = permission.request {
        bluetoothOff = !runCatching { manager?.adapter?.isEnabled == true }.getOrDefault(false)
        if (!bluetoothOff) {
            model.scan()
        } else if (manager?.adapter != null) {
            bluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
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
    LaunchedEffect(Unit) {
        model.refreshBonded()
    }
    DisposableEffect(Unit) {
        onDispose {
            model.stopScan()
            model.dismissResult()
        }
    }
    Page(stringResource(BleStrings.string.bind_title), back, action = {
        Text(stringResource(R.string.bind_step, step), Modifier.padding(end = 12.dp), style = MaterialTheme.typography.labelSmall)
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ScanHeader(step, scanning, running)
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
                        if (permission.denied || bluetoothOff) {
                            item { ErrorBanner(stringResource(if (bluetoothOff) R.string.bind_bluetooth_off else R.string.permission_ble)) }
                        } else {
                            if (ui.bonded.isNotEmpty()) {
                                item {
                                    BondedAudioPanel(
                                        devices = ui.bonded,
                                        snapshot = ui.snapshot,
                                        sppStatus = ui.sppStatus,
                                        onInspect = { dev -> permission.request { model.inspectBonded(dev) } },
                                        onEnableSwitch = { dev -> permission.request { model.enableOfflineSwitch(dev) } },
                                        onActivate = { mac, name -> connect(Earbud(mac, name, 0)) }
                                    )
                                }
                            }
                            item { FinderFeedback(ui.scan, showLoading = false) }
                            if (ui.earbuds.isEmpty() && ui.scan is UiState.Data) {
                                item {
                                    Panel {
                                        Text(stringResource(R.string.bind_empty))
                                        Text(stringResource(R.string.bind_empty_help))
                                    }
                                }
                            }
                            itemsIndexed(ui.earbuds, key = { _, earbud -> earbud.address }) { index, earbud ->
                                ScanResult(earbud, index == 0) { connect(earbud) }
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
                                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                                    if (running && !reduced) CircularWavyProgressIndicator(Modifier.size(96.dp))
                                    Box(Modifier.size(68.dp).background(colors.primaryContainer, AcousticCircle), contentAlignment = Alignment.Center) {
                                        FinderIcon(R.drawable.finder_bluetooth, modifier = Modifier.size(30.dp), tint = colors.onPrimaryContainer)
                                    }
                                }
                                for (value in BindingStep.entries) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                    ) {
                                        if (value.ordinal < activeStep.ordinal) FinderIcon(R.drawable.finder_check, tint = colors.tertiary)
                                        Text(
                                            stringResource(stepLabel(value)),
                                            style = if (value == activeStep) {
                                                MaterialTheme.typography.titleSmallEmphasized
                                            } else {
                                                MaterialTheme.typography.bodyMedium
                                            },
                                            color = if (value == activeStep) colors.primary else colors.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            if (current is BindingState.Failed) {
                                val error = asProtocol(current.error)
                                ErrorBanner(errorText(error.code, error.problem.name, error.detail), urgent = true)
                            }
                        }
                    }

                    3 -> if (current is BindingState.Complete) {
                        Panel(color = colors.tertiaryContainer) {
                            FinderIcon(R.drawable.finder_check, tint = colors.onTertiaryContainer)
                            Text(
                                stringResource(R.string.bind_success, current.name),
                                style = MaterialTheme.typography.headlineMediumEmphasized,
                                color = colors.onTertiaryContainer,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            )
                            Text(stringResource(R.string.devices_sync_wait), color = colors.onTertiaryContainer, style = MaterialTheme.typography.bodyMedium)
                            PendingBatteryTriad()
                        }
                    }
                }
            }
            when (current) {
                is BindingState.Complete -> FinderButton(stringResource(R.string.bind_finish_devices), {
                    model.dismissResult()
                    back()
                }, Modifier.fillMaxWidth())

                is BindingState.Running -> OutlinedButton(model::cancelBinding, Modifier.fillMaxWidth()) { Text(stringResource(R.string.bind_cancel_connection)) }

                is BindingState.Failed -> FinderButton(
                    stringResource(if (selected == null) R.string.bind_scan_retry else R.string.bind_retry),
                    {
                        selected?.let(::connect) ?: run {
                            model.dismissResult()
                            scan()
                        }
                    },
                    Modifier.fillMaxWidth()
                )

                BindingState.Idle -> FinderButton(
                    stringResource(if (ui.scan is UiState.Data) R.string.bind_scan_retry else R.string.bind_scan),
                    ::scan,
                    Modifier.fillMaxWidth(),
                    enabled = !scanning,
                    busyLabel = stringResource(R.string.bind_scanning).takeIf { scanning }
                )
            }
        }
    }
}

@Composable
private fun ScanHeader(step: Int, scanning: Boolean, connecting: Boolean) {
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
        Column(Modifier.fillMaxWidth().then(glow), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (active) Box(Modifier.fillMaxWidth().height(2.dp).background(Brush.horizontalGradient(listOf(colors.primary, colors.tertiary))))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(46.dp).background(colors.primaryContainer, AcousticCircle), contentAlignment = Alignment.Center) {
                    FinderIcon(R.drawable.finder_bluetooth, tint = colors.onPrimaryContainer)
                }
                Text(
                    stringResource(
                        when (step) {
                            1 -> R.string.bind_open_case
                            2 -> R.string.bind_register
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
        Text("已连接蓝牙耳机（SPP 离线查找）", style = MaterialTheme.typography.titleSmallEmphasized)
        Text(
            "通过经典蓝牙 SPP 读取耳机离线查找状态、开关与真实 Find Network MAC。",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant
        )
        FinderFeedback(sppStatus, showLoading = true)
        for (device in devices) {
            val current = snapshot?.takeIf { it.btMac == device.address }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(device.name, style = MaterialTheme.typography.titleSmall)
                    val masked = device.address.split(':').mapIndexed { idx, p -> if (idx in 2..3) "**" else p }.joinToString(":")
                    Text(masked, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                FinderButton(
                    label = if (current == null) "读取状态" else "刷新",
                    onClick = { onInspect(device) },
                    tonal = true,
                    enabled = sppStatus !is UiState.Loading,
                    height = 40.dp
                )
            }
            if (current != null) {
                val info = current.info
                val fnMac = info.findNetworkMac
                val readyText = when {
                    info.isReady -> "已就绪 (ready=0)"
                    info.readyStatus >= 0 -> "未就绪 (ready=${info.readyStatus}，请将双耳放入充电盒并开盖)"
                    else -> "未知"
                }
                val activeText = "左耳:${if (info.leftActivated) "已激活" else "未激活"} · " +
                    "右耳:${if (info.rightActivated) "已激活" else "未激活"} · " +
                    "盒:${if (info.boxActivated) "已激活" else "未激活"}"
                val sw = current.switchState
                val switchText = if (sw == null) {
                    "开关: 未返回"
                } else {
                    "开关: 左=${if (sw.leftEnabled) "开" else "关"} 右=${if (sw.rightEnabled) "开" else "关"} 盒=${if (sw.boxEnabled) "开" else "关"}"
                }
                Text("FindNetwork MAC: ${fnMac.ifBlank { "无" }}", style = MaterialTheme.typography.bodySmall)
                Text("就绪: $readyText", style = MaterialTheme.typography.bodySmall)
                Text(activeText, style = MaterialTheme.typography.bodySmall)
                Text(switchText, style = MaterialTheme.typography.bodySmall)
                if (info.boxVersion.isNotBlank()) {
                    Text("充电盒版本: ${info.boxVersion}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (sw != null && !sw.anyEnabled) {
                        OutlinedButton(
                            onClick = { onEnableSwitch(device) },
                            enabled = sppStatus !is UiState.Loading,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("开启离线开关")
                        }
                    }
                    FinderButton(
                        label = "激活远程定位",
                        onClick = { onActivate(fnMac.ifBlank { device.address }, device.name) },
                        enabled = fnMac.isNotBlank() && sppStatus !is UiState.Loading,
                        modifier = Modifier.weight(1f),
                        height = 40.dp
                    )
                }
            }
        }
    }
}

@Composable
private fun ScanResult(earbud: Earbud, first: Boolean, connect: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val border = if (first) Modifier.border(1.dp, scheme.tertiary.copy(alpha = 0.45f), MaterialTheme.shapes.large) else Modifier
    Panel(border, if (first) scheme.surfaceContainerHigh else scheme.surfaceContainerLow) {
        Text(earbud.name, style = MaterialTheme.typography.titleMediumEmphasized)
        val masked = earbud.address.split(':').mapIndexed { index, part -> if (index in 2..3) "**" else part }.joinToString(":")
        Text(masked, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        if (first) StatusPill(stringResource(R.string.bind_nearest), scheme.tertiaryContainer, scheme.onTertiaryContainer)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FinderIcon(R.drawable.finder_signal, tint = scheme.secondary)
            Text(stringResource(R.string.bind_rssi, earbud.rssi), Modifier.weight(1f), style = MaterialTheme.typography.labelMediumEmphasized)
            FinderButton(stringResource(BleStrings.string.bind_connect), connect, tonal = true, height = 40.dp)
        }
    }
}

private fun stepLabel(step: BindingStep): Int = when (step) {
    BindingStep.CONNECT -> BleStrings.string.bind_connect
    BindingStep.C0 -> R.string.bind_c0
    BindingStep.REGISTER -> R.string.bind_register
    BindingStep.KEY_ROLL -> R.string.bind_key_roll
    BindingStep.COMPLETE -> R.string.bind_complete
}
