@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.zxilly.freeclipfinder.ui.devices

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.zxilly.freeclipfinder.R
import dev.zxilly.freeclipfinder.ble.GattClient
import dev.zxilly.freeclipfinder.model.CoordinateSystem
import dev.zxilly.freeclipfinder.model.DeviceEntry
import dev.zxilly.freeclipfinder.model.Point
import dev.zxilly.freeclipfinder.model.Position
import dev.zxilly.freeclipfinder.model.UiState
import dev.zxilly.freeclipfinder.ui.components.ErrorBanner
import dev.zxilly.freeclipfinder.ui.components.FinderChoices
import dev.zxilly.freeclipfinder.ui.components.FinderFeedback
import dev.zxilly.freeclipfinder.ui.components.FinderIcon
import dev.zxilly.freeclipfinder.ui.components.FinderLoading
import dev.zxilly.freeclipfinder.ui.components.Page
import dev.zxilly.freeclipfinder.ui.components.Panel
import dev.zxilly.freeclipfinder.ui.components.StatusPill
import dev.zxilly.freeclipfinder.ui.components.rememberRuntimePermissions
import dev.zxilly.freeclipfinder.ui.theme.LocalFinderColors
import dev.zxilly.freeclipfinder.ui.theme.LocalUiPreferences
import dev.zxilly.freeclipfinder.ui.theme.MapApp
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DeviceDetailScreen(
    entry: DeviceEntry?,
    detail: DetailUi?,
    list: UiState<Unit>,
    model: DevicesViewModel,
    back: () -> Unit,
    settings: () -> Unit
) {
    val state = detail ?: DetailUi()
    val colors = MaterialTheme.colorScheme
    val palette = LocalFinderColors.current
    val preferences = LocalUiPreferences.current
    val permission = rememberRuntimePermissions(remember { GattClient.permissions() })
    var unpair by remember(entry?.key) { mutableStateOf<String?>(null) }
    var confirm by remember(entry?.key) { mutableStateOf(false) }
    var near by remember(entry?.key) { mutableStateOf(false) }
    var recenterToken by remember(entry?.key) { mutableIntStateOf(0) }
    val ringTarget = remember { BringIntoViewRequester() }
    LaunchedEffect(state.ring) { if (state.ring != null) ringTarget.bringIntoView() }
    Page(entry?.device?.displayName ?: stringResource(R.string.details), back, barColor = colors.surface.copy(alpha = 0.9f)) { padding ->
        if (entry == null) {
            Column(Modifier.padding(padding).padding(16.dp)) {
                when (list) {
                    UiState.Idle, UiState.Loading -> FinderLoading(stringResource(R.string.loading), 40.dp)

                    is UiState.Error -> {
                        FinderFeedback(list)
                        TextButton(onClick = model::refreshDevices) { Text(stringResource(R.string.refresh)) }
                    }

                    is UiState.Data -> {
                        Text(stringResource(R.string.device_no_longer_listed))
                        TextButton(onClick = back) { Text(stringResource(R.string.device_return_to_list)) }
                    }
                }
            }
            return@Page
        }
        val result = state.latestLocation ?: entry.device.locateResult
        var selectedPosition by remember(result.positions) { mutableIntStateOf(0) }
        val position = result.positions.getOrNull(selectedPosition)
        val busy = state.actions is UiState.Loading
        val method = state.ring ?: if (state.keyNames.isNotEmpty() && (near || !entry.device.canBell)) SoundMethod.NEARBY else SoundMethod.REMOTE
        val supported = entry.device.canBell || state.keyNames.isNotEmpty()
        val ringing = state.ring != null
        val stopSupported = method == SoundMethod.NEARBY || entry.canStopBell
        val canRing = !busy && if (ringing && stopSupported) true else method == SoundMethod.NEARBY || state.cooldown == 0
        fun send(stop: Boolean) {
            if (method == SoundMethod.NEARBY) {
                permission.request { model.ring(entry, stop, near = true) }
            } else {
                model.ring(entry, stop, near = false)
            }
        }
        val canLocate = state.canLocate(entry)
        val loading = state.location is UiState.Loading || list is UiState.Loading
        val locationError = state.location is UiState.Error
        val warning = when {
            !canLocate -> R.string.device_unpaired_key
            loading && position == null -> R.string.location_loading
            locationError && position != null -> R.string.location_failed_cached
            locationError -> R.string.location_failed
            position == null -> R.string.location_empty
            position.time?.let { System.currentTimeMillis() - it > 86_400_000L } == true -> R.string.location_old
            result.stale -> R.string.location_last_known
            else -> null
        }
        BoxWithConstraints(Modifier.padding(padding)) {
            val mapHeight = if (canLocate) (maxHeight * 0.44f).coerceIn(260.dp, 380.dp) else 148.dp
            val compact = maxHeight < 570.dp
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                val mapShape = MaterialTheme.shapes.extraLarge
                Box(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .fillMaxWidth()
                        .height(mapHeight)
                        .clip(mapShape)
                        .background(colors.surfaceContainerLow)
                        .border(1.dp, colors.outlineVariant.copy(alpha = 0.45f), mapShape)
                ) {
                    if (position != null) {
                        EmbeddedLocationMap(
                            positions = result.positions,
                            selectedIndex = selectedPosition,
                            recenterToken = recenterToken,
                            modifier = Modifier.matchParentSize()
                        )
                    } else {
                        EmptyLocationGrid(Modifier.matchParentSize())
                    }
                    if (warning != null) {
                        StatusPill(
                            stringResource(warning),
                            palette.warningContainer,
                            palette.onWarningContainer,
                            modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
                        )
                    }
                    if (loading && canLocate) {
                        Box(Modifier.align(Alignment.TopEnd).padding(12.dp)) {
                            FinderLoading(stringResource(R.string.loading), 44.dp, contained = true)
                        }
                    } else if (position != null) {
                        FilledTonalIconButton(
                            onClick = { recenterToken += 1 },
                            modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).size(40.dp),
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = colors.surfaceContainerHigh.copy(alpha = 0.92f),
                                contentColor = colors.primary
                            )
                        ) {
                            FinderIcon(R.drawable.finder_pin, stringResource(R.string.location_recenter), Modifier.size(20.dp))
                        }
                    }
                    Column(
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (canLocate) LocationToolbar(position, loading) { model.locate(entry) }
                    }
                }

                if (!canLocate) {
                    Panel(Modifier.padding(horizontal = 16.dp)) {
                        Text(stringResource(R.string.device_import_needed))
                        TextButton(onClick = settings) { Text(stringResource(R.string.device_open_transfer)) }
                    }
                } else if (position != null || locationError || state.checkedAt != null) {
                    Panel(Modifier.padding(horizontal = 16.dp), colors.surfaceContainerHigh, shape = MaterialTheme.shapes.extraLarge) {
                        Text(
                            stringResource(R.string.location_title),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = colors.primary
                        )
                        if (result.positions.size > 1) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                result.positions.forEachIndexed { index, _ ->
                                    FilterChip(index == selectedPosition, { selectedPosition = index }, {
                                        Text(stringResource(R.string.location_position, index + 1))
                                    })
                                }
                            }
                        }
                        position?.let { LocationReadout(it) }
                        if (!loading && !locationError) {
                            state.checkedAt?.let {
                                val locale = LocalConfiguration.current.locales[0]
                                DetailInfoRow(
                                    stringResource(R.string.location_checked),
                                    DateFormat.getTimeInstance(DateFormat.MEDIUM, locale).format(Date(it))
                                )
                            }
                        }
                        FinderFeedback(state.location, showLoading = false)
                    }
                }

                if (supported) {
                    Panel(Modifier.padding(horizontal = 16.dp), colors.surfaceContainerHigh, shape = MaterialTheme.shapes.extraLarge) {
                        Text(
                            stringResource(R.string.ring_title),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = colors.primary
                        )
                        if (entry.device.canBell && state.keyNames.isNotEmpty() && !ringing) {
                            FinderChoices(SoundMethod.entries, method, {
                                stringResource(if (it == SoundMethod.REMOTE) R.string.ring_remote_mode else R.string.ring_nearby_mode)
                            }) { near = it == SoundMethod.NEARBY }
                        }
                        val text = when {
                            ringing && stopSupported && method == SoundMethod.NEARBY -> R.string.ring_near_stop
                            ringing && stopSupported -> R.string.ring_cloud_stop
                            method == SoundMethod.NEARBY -> R.string.ring_near
                            else -> R.string.ring_cloud
                        }
                        Column(Modifier.fillMaxWidth().bringIntoViewRequester(ringTarget)) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                RingHero(
                                    stringResource(text),
                                    ringing,
                                    busy,
                                    canRing,
                                    compact,
                                    state.cooldown.takeIf { method == SoundMethod.REMOTE }
                                ) {
                                    if (ringing && stopSupported) {
                                        send(true)
                                    } else if (preferences.confirmRing) {
                                        confirm = true
                                    } else {
                                        send(false)
                                    }
                                }
                            }
                            Column(
                                Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                if (ringing) Text(stringResource(R.string.ring_status_sent), color = colors.error, style = MaterialTheme.typography.titleMediumEmphasized)
                                if (state.sentStop) Text(stringResource(R.string.ring_status_stop), color = colors.tertiary, style = MaterialTheme.typography.titleMediumEmphasized)
                                if (state.cooldown > 0) {
                                    if (ringing) {
                                        Text(
                                            String.format(Locale.ROOT, "%02d:%02d", state.cooldown / 60, state.cooldown % 60),
                                            style = MaterialTheme.typography.displaySmallEmphasized
                                        )
                                    }
                                    Text(stringResource(R.string.ring_cooldown, state.cooldown), style = MaterialTheme.typography.bodySmall)
                                } else if (!ringing) {
                                    Text(stringResource(R.string.ring_safety), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                            }
                        }
                        if (state.ring != SoundMethod.REMOTE && entry.canStopBell) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                TextButton(onClick = { model.ring(entry, stop = true, near = false) }, enabled = !busy) {
                                    Text(stringResource(R.string.ring_cloud_stop))
                                }
                            }
                        }
                        if (state.ring != SoundMethod.NEARBY && state.keyNames.isNotEmpty()) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                TextButton(onClick = { permission.request { model.ring(entry, stop = true, near = true) } }, enabled = !busy) {
                                    Text(stringResource(R.string.ring_near_stop))
                                }
                            }
                        }
                        FinderFeedback(state.actions)
                        if (permission.denied) ErrorBanner(stringResource(R.string.permission_ble))
                    }
                } else if (state.actions is UiState.Error) {
                    Panel(Modifier.padding(horizontal = 16.dp)) {
                        FinderFeedback(state.actions)
                    }
                }

                Panel(Modifier.padding(horizontal = 16.dp)) {
                    Text(entry.device.displayName, style = MaterialTheme.typography.titleMediumEmphasized)
                    BatteryTriad(entry, result)
                    if (entry.device.model.isNotBlank()) {
                        DetailInfoRow(stringResource(R.string.device_model_label), entry.device.model)
                    }
                    if (entry.device.firmware.isNotBlank()) {
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
                        DetailInfoRow(stringResource(R.string.device_firmware_label), entry.device.firmware)
                    }
                    if (entry.device.sn.isNotBlank()) {
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
                        DetailInfoRow(stringResource(R.string.device_serial_label), entry.device.sn, selectable = true)
                    }
                    if (state.keyNames.isNotEmpty()) {
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
                        state.keyNames.entries.forEachIndexed { index, (fid, name) ->
                            val suffix = if (state.keyNames.size > 1) " #${index + 1} (…${fid.takeLast(4)})" else ""
                            OutlinedButton(
                                onClick = { unpair = fid },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                                shape = CircleShape,
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.error),
                                border = BorderStroke(1.dp, colors.error.copy(alpha = 0.45f))
                            ) {
                                Text(stringResource(R.string.unpair_device, name.ifBlank { fid } + suffix))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        if (confirm) {
            RingConfirmation({ confirm = false }) {
                confirm = false
                send(false)
            }
        }
        unpair?.let { fid ->
            var nearby by remember(fid) { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { unpair = null },
                title = { Text(stringResource(R.string.unpair_title)) },
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(nearby, onCheckedChange = { nearby = it })
                        Text(stringResource(R.string.unpair_nearby))
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        unpair = null
                        if (nearby) permission.request { model.unpair(entry, fid, nearby = true) } else model.unpair(entry, fid, nearby = false)
                    }) { Text(stringResource(R.string.unpair_confirm)) }
                },
                dismissButton = { TextButton(onClick = { unpair = null }) { Text(stringResource(R.string.cancel)) } }
            )
        }
    }
}

@Composable
internal fun RingConfirmation(dismiss: () -> Unit, ring: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.ring_start_confirm)) },
        text = { Text(stringResource(R.string.ring_safety)) },
        confirmButton = { TextButton(onClick = ring) { Text(stringResource(R.string.ring_start_confirm)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
private fun EmptyLocationGrid(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val gap = 24.dp.toPx()
            for (i in 0..(size.width / gap).toInt()) {
                val x = i * gap
                drawLine(colors.outlineVariant.copy(alpha = 0.35f), Offset(x, 0f), Offset(x, size.height))
            }
            for (i in 0..(size.height / gap).toInt()) {
                val y = i * gap
                drawLine(colors.outlineVariant.copy(alpha = 0.35f), Offset(0f, y), Offset(size.width, y))
            }
        }
        Box(
            Modifier.size(56.dp).background(colors.surfaceContainerHigh, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            FinderIcon(R.drawable.finder_pin, modifier = Modifier.size(26.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun LocationReadout(position: Position) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    val sourceText = when (position.system) {
        CoordinateSystem.WGS84 -> "WGS-84"
        CoordinateSystem.GCJ02 -> "GCJ-02"
        CoordinateSystem.BD09 -> "BD-09"
    }
    DetailInfoRow(stringResource(R.string.location_wgs_label), position.wgs84.display(), selectable = true)
    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
    DetailInfoRow(stringResource(R.string.location_source_label), sourceText)
    position.accuracy?.let { accuracy ->
        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
        DetailInfoRow(
            stringResource(R.string.location_accuracy_label),
            stringResource(R.string.location_accuracy_value, accuracy)
        )
    }
    position.time?.let { time ->
        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
        DetailInfoRow(
            stringResource(R.string.location_time_label),
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM, locale).format(Date(time))
        )
    }
}

@Suppress("DEPRECATION")
@Composable
private fun LocationToolbar(position: Position?, loading: Boolean, refresh: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val maps = LocalUiPreferences.current.map
    val palette = LocalFinderColors.current
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.extraLargeIncreased
    var failed by remember(position) { mutableStateOf(false) }
    var copied by remember(position) { mutableStateOf(false) }
    val largeText = LocalDensity.current.fontScale >= 1.5f
    val controls: @Composable () -> Unit = {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LocationAction(R.string.location_refresh, R.string.refresh, largeText, refresh, !loading)
            if (position != null) {
                LocationAction(R.string.location_map, R.string.location_map_short, largeText, {
                    val coordinates = if (maps == MapApp.GOOGLE) position.wgs84 else position.gcj02
                    val geo = ("geo:" + coordinates.display()).toUri()
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, geo).setPackage(maps.packageName))
                        failed = false
                    } catch (_: ActivityNotFoundException) {
                        failed = true
                    }
                })
                val copyLabel = if (copied) R.string.location_copied else R.string.location_copy
                LocationAction(copyLabel, if (copied) copyLabel else R.string.location_copy_short, largeText, {
                    clipboard.setText(AnnotatedString(position.original.latitude.toString() + "," + position.original.longitude))
                    copied = true
                })
            }
        }
    }
    if (largeText) {
        Box(Modifier.padding(horizontal = 8.dp)) { controls() }
    } else {
        HorizontalFloatingToolbar(
            expanded = true,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp).border(
                1.dp,
                Brush.verticalGradient(listOf(palette.translucentHighlight, colors.outlineVariant.copy(alpha = 0.35f))),
                shape
            ),
            colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
                toolbarContainerColor = colors.surfaceContainerHigh.copy(alpha = palette.toolbarAlpha),
                toolbarContentColor = colors.onSurface
            ),
            shape = shape,
            expandedShadowElevation = 6.dp
        ) { controls() }
    }
    if (failed) ErrorBanner(stringResource(R.string.error_map))
}

@Composable
private fun LocationAction(label: Int, compactLabel: Int, largeText: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    val description = stringResource(label)
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = description }) {
        Text(stringResource(if (largeText) label else compactLabel))
    }
}

private fun Point.display() = String.format(Locale.ROOT, "%.6f,%.6f", latitude, longitude)

@Composable
private fun DetailInfoRow(label: String, value: String, selectable: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            if (selectable) {
                SelectionContainer {
                    Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
                }
            } else {
                Text(value, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
