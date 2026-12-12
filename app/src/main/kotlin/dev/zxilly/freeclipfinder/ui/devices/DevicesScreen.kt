@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.zxilly.freeclipfinder.ui.devices

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.zxilly.freeclipfinder.R
import dev.zxilly.freeclipfinder.ble.GattClient
import dev.zxilly.freeclipfinder.ble.R as BleStrings
import dev.zxilly.freeclipfinder.model.Battery
import dev.zxilly.freeclipfinder.model.DeviceEntry
import dev.zxilly.freeclipfinder.model.DeviceGroup
import dev.zxilly.freeclipfinder.model.LocationResult
import dev.zxilly.freeclipfinder.model.UiState
import dev.zxilly.freeclipfinder.ui.components.FinderButton
import dev.zxilly.freeclipfinder.ui.components.FinderFeedback
import dev.zxilly.freeclipfinder.ui.components.FinderIcon
import dev.zxilly.freeclipfinder.ui.components.FinderLoading
import dev.zxilly.freeclipfinder.ui.components.StatusPill
import dev.zxilly.freeclipfinder.ui.components.rememberRuntimePermissions
import dev.zxilly.freeclipfinder.ui.theme.AcousticArch
import dev.zxilly.freeclipfinder.ui.theme.LocalFinderColors
import dev.zxilly.freeclipfinder.ui.theme.LocalReducedMotion
import dev.zxilly.freeclipfinder.ui.theme.LocalUiPreferences
import dev.zxilly.freeclipfinder.ui.theme.acousticGlow
import java.text.DateFormat
import java.util.Date

@Composable
fun DeviceListScreen(ui: DevicesUi, model: DevicesViewModel, settings: () -> Unit, bind: () -> Unit, detail: (DeviceEntry) -> Unit) {
    val refreshing = ui.refreshing
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val colors = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    val preferences = LocalUiPreferences.current
    val permission = rememberRuntimePermissions(remember { GattClient.permissions() })
    var confirm by remember { mutableStateOf<DeviceEntry?>(null) }
    fun ring(entry: DeviceEntry) {
        val near = entry.group == DeviceGroup.TAG || !entry.device.canBell
        if (near) {
            permission.request {
                model.ring(entry, stop = false, near = true)
                detail(entry)
            }
        } else {
            model.ring(entry, stop = false, near = false)
            detail(entry)
        }
    }
    val onRing: (DeviceEntry) -> Unit = { if (preferences.confirmRing) confirm = it else ring(it) }
    val featured = ui.devices.firstOrNull { entry ->
        val data = ui.details[entry.key]?.latestLocation ?: entry.device.locateResult
        !data.stale && entry.device.peripheralType == "1" && (data.components.any { it.battery != null } || data.positions.isNotEmpty())
    }?.key
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            Column {
                MediumFlexibleTopAppBar(
                    title = {
                        Text(
                            stringResource(R.string.app_name),
                            style = if (scroll.state.collapsedFraction > 0.8f) {
                                MaterialTheme.typography.titleLargeEmphasized
                            } else {
                                MaterialTheme.typography.headlineMediumEmphasized
                            }
                        )
                    },
                    subtitle = {
                        Text(
                            when {
                                ui.list is UiState.Loading -> stringResource(R.string.device_syncing)

                                refreshing -> stringResource(R.string.location_loading)

                                ui.list is UiState.Error -> stringResource(R.string.device_sync_failed)

                                ui.lastSync != null -> stringResource(
                                    R.string.device_list_synced,
                                    DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(Date(ui.lastSync))
                                )

                                else -> stringResource(R.string.devices_sync_wait)
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    actions = {
                        TextButton(onClick = model::refreshDevices, enabled = !refreshing) { Text(stringResource(R.string.refresh)) }
                        TextButton(onClick = settings) { Text(stringResource(R.string.settings_title)) }
                    },
                    scrollBehavior = scroll,
                    colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = colors.surface.copy(alpha = 0.90f))
                )
                if (scroll.state.overlappedFraction > 0.01f) HorizontalDivider(thickness = 0.5.dp, color = colors.outlineVariant.copy(alpha = 0.5f))
            }
        },
        floatingActionButton = {
            if (ui.devices.isNotEmpty() || ui.list !is UiState.Data) {
                val bindLabel = stringResource(BleStrings.string.bind_title)
                ExtendedFloatingActionButton(
                    onClick = bind,
                    modifier = Modifier.semantics { contentDescription = bindLabel },
                    icon = { FinderIcon(R.drawable.finder_plus) },
                    text = { Text(bindLabel) }
                )
            }
        }
    ) { padding ->
        PullToRefreshBox(
            refreshing,
            model::refreshDevices,
            Modifier.fillMaxSize().padding(padding),
            indicator = {
                if (refreshing && ui.devices.isEmpty()) {
                    Box(Modifier.align(Alignment.TopCenter).padding(8.dp)) {
                        FinderLoading(stringResource(R.string.loading), 40.dp, contained = true)
                    }
                }
            }
        ) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (ui.list is UiState.Error) {
                    item { FinderFeedback(ui.list, showLoading = false) }
                }
                if (ui.devices.isEmpty() && ui.list is UiState.Data) {
                    item { EmptyDevices(bind, model::refreshDevices) }
                } else {
                    for (group in DeviceGroup.entries) {
                        val entries = ui.devices.filter { it.group == group }
                        if (entries.isEmpty()) continue
                        item {
                            Text(
                                stringResource(
                                    when (group) {
                                        DeviceGroup.OWNED -> R.string.group_owned
                                        DeviceGroup.SHARED -> R.string.group_shared
                                        DeviceGroup.TAG -> R.string.group_tags
                                    }
                                ),
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                color = colors.primary
                            )
                        }
                        items(entries, key = { it.key }) { entry ->
                            val state = ui.details[entry.key] ?: DetailUi()
                            val result = state.latestLocation ?: entry.device.locateResult
                            DeviceCard(entry, result, entry.key == featured, state, { detail(entry) }, { onRing(entry) })
                        }
                    }
                }
            }
        }
    }
    confirm?.let { entry ->
        RingConfirmation({ confirm = null }) {
            confirm = null
            ring(entry)
        }
    }
}

@Composable
private fun EmptyDevices(bind: () -> Unit, refresh: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(top = 40.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(Modifier.size(88.dp).background(colors.surfaceContainerHigh, AcousticArch), contentAlignment = Alignment.Center) {
            FinderIcon(R.drawable.finder_earbuds, modifier = Modifier.size(38.dp), tint = colors.primary)
        }
        Text(stringResource(R.string.devices_empty_title), style = MaterialTheme.typography.titleMediumEmphasized)
        Text(stringResource(R.string.devices_empty_hint), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = colors.onSurfaceVariant)
        FinderButton(stringResource(BleStrings.string.bind_title), bind, icon = R.drawable.finder_plus)
        TextButton(onClick = refresh) { Text(stringResource(R.string.refresh)) }
    }
}

@Composable
private fun DeviceCard(entry: DeviceEntry, location: LocationResult, hero: Boolean, state: DetailUi, open: () -> Unit, ring: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    val dark = LocalFinderColors.current.dark
    val glow = if (hero) {
        Modifier.acousticGlow(
            180.dp,
            colors.primary.copy(alpha = if (dark) 0.18f else 0.09f),
            colors.tertiary.copy(alpha = if (dark) 0.10f else 0.05f),
            Offset(0.94f, 0.07f)
        )
    } else {
        Modifier
    }
    val hasKeys = state.keyNames.isNotEmpty()
    val status = when {
        entry.group == DeviceGroup.TAG && !hasKeys -> R.string.device_unpaired_key
        state.location is UiState.Loading -> R.string.location_refreshing
        state.location is UiState.Error && location.positions.isNotEmpty() -> R.string.location_failed_cached
        state.location is UiState.Error -> R.string.location_failed
        location.stale && location.positions.isNotEmpty() -> R.string.location_last_known
        location.positions.firstOrNull()?.time?.let { System.currentTimeMillis() - it > 86_400_000L } == true -> R.string.location_last_known
        location.positions.isNotEmpty() -> R.string.location_available
        else -> R.string.location_empty
    }
    Card(
        Modifier.fillMaxWidth(),
        shape = if (hero) MaterialTheme.shapes.extraLarge else MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = if (hero) colors.surfaceContainerHigh else colors.surfaceContainerLow),
        border = if (hero) BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.4f)) else null
    ) {
        Column(Modifier.fillMaxWidth().then(glow).clickable(onClick = open).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                    FinderIcon(R.drawable.finder_earbuds, tint = colors.onPrimaryContainer)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        entry.device.displayName,
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                    if (entry.device.model.isNotBlank() && entry.device.model != entry.device.displayName) {
                        Text(entry.device.model, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                StatusPill(
                    stringResource(status),
                    if (hero) colors.tertiaryContainer else colors.surfaceContainerHighest,
                    if (hero) colors.onTertiaryContainer else colors.onSurfaceVariant
                )
            }
            location.positions.firstOrNull()?.time?.let {
                Text(
                    stringResource(R.string.location_time, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM, locale).format(Date(it))),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
            }
            BatteryTriad(entry, location)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val needsKey = entry.group == DeviceGroup.TAG && !hasKeys
                FinderButton(
                    stringResource(if (needsKey) R.string.device_import_help else R.string.devices_controls),
                    open,
                    Modifier.weight(1f),
                    icon = if (needsKey) null else R.drawable.finder_pin,
                    height = 48.dp
                )
                if (!needsKey && (entry.device.canBell || entry.group == DeviceGroup.TAG)) {
                    val isNearby = entry.group == DeviceGroup.TAG || !entry.device.canBell
                    val ringEnabled = if (isNearby) {
                        hasKeys && state.actions !is UiState.Loading
                    } else {
                        state.cooldown == 0 && state.actions !is UiState.Loading
                    }
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        val ringLabel = stringResource(if (isNearby) R.string.ring_near else R.string.ring_cloud)
                        SplitButtonLayout(
                            leadingButton = {
                                SplitButtonDefaults.TonalLeadingButton(
                                    onClick = ring,
                                    enabled = ringEnabled,
                                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = ringLabel }
                                ) {
                                    Text(stringResource(R.string.ring_quick))
                                }
                            },
                            trailingButton = {
                                SplitButtonDefaults.TonalTrailingButton(
                                    checked = expanded,
                                    onCheckedChange = { expanded = it },
                                    enabled = ringEnabled,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    FinderIcon(R.drawable.finder_more, stringResource(R.string.ring_transport))
                                }
                            }
                        )
                        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                            DropdownMenuItem(
                                { Text(ringLabel) },
                                {
                                    expanded = false
                                    ring()
                                },
                                enabled = ringEnabled
                            )
                            DropdownMenuItem({ Text(stringResource(R.string.devices_controls)) }, {
                                expanded = false
                                open()
                            })
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BatteryTriad(entry: DeviceEntry, result: LocationResult) {
    val parts = if (entry.device.peripheralType == "1") listOf("1", "2", "0") else result.components.map { it.id }
    val values = parts.map { id ->
        val label = when (id) {
            "0" -> R.string.battery_case
            "1" -> R.string.battery_left
            "2" -> R.string.battery_right
            else -> R.string.battery_part
        }
        label to result.components.firstOrNull { it.id == id }?.battery
    }
    if (result.battery == null || values.any { it.second != null }) BatterySlots(values)
    result.battery?.let { BatterySlot(R.string.battery_device, Battery(it, false), Modifier.fillMaxWidth()) }
}

@Composable
internal fun PendingBatteryTriad() {
    BatterySlots(listOf(R.string.battery_left, R.string.battery_right, R.string.battery_case).map { it to null })
}

@Composable
private fun BatterySlots(values: List<Pair<Int, Battery?>>) {
    if (values.isNotEmpty()) {
        if (LocalDensity.current.fontScale >= 1.5f || values.size > 3) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                values.forEach { (label, battery) -> BatterySlot(label, battery, Modifier.fillMaxWidth()) }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                values.forEach { (label, battery) -> BatterySlot(label, battery, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun BatterySlot(label: Int, battery: Battery?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalFinderColors.current
    val reduced = LocalReducedMotion.current
    val motion = MaterialTheme.motionScheme
    val level = battery?.percentage
    val meter = when {
        level == null -> colors.outline
        level < 20 -> colors.error
        level < 40 -> palette.warning
        else -> colors.tertiary
    }
    val fill by animateFloatAsState((level ?: 0) / 100f, if (reduced) snap() else motion.defaultSpatialSpec(), label = "battery level")
    Column(
        modifier.background(
            when {
                level == null -> colors.surfaceContainerLow
                palette.dark -> colors.surfaceContainer
                else -> colors.surfaceContainerLowest
            },
            MaterialTheme.shapes.medium
        ).heightIn(min = 84.dp).padding(12.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.labelMediumEmphasized, color = colors.onSurfaceVariant)
            if (battery?.charging == true) {
                FinderIcon(R.drawable.finder_charge, stringResource(R.string.battery_loading), Modifier.size(14.dp), meter)
            } else if (level != null && level < 20) {
                FinderIcon(R.drawable.finder_error, stringResource(R.string.battery_low), Modifier.size(14.dp), meter)
            }
        }
        AnimatedContent(level, transitionSpec = {
            if (reduced) {
                fadeIn(snap()) togetherWith fadeOut(snap())
            } else {
                (slideInVertically(motion.fastSpatialSpec()) { it / 3 } + fadeIn(motion.fastEffectsSpec())) togetherWith
                    (slideOutVertically(motion.fastSpatialSpec()) { -it / 3 } + fadeOut(motion.fastEffectsSpec()))
            }
        }, label = "battery digits") {
            Text(
                if (it == null) stringResource(R.string.battery_unavailable) else stringResource(R.string.battery_percent, it),
                style = MaterialTheme.typography.headlineSmallEmphasized,
                color = if (it == null) colors.onSurfaceVariant else colors.onSurface
            )
        }
        LinearProgressIndicator(
            progress = { fill.coerceIn(0f, 1f) },
            Modifier.fillMaxWidth().height(4.dp),
            color = meter,
            trackColor = colors.surfaceContainerHighest,
            gapSize = 0.dp,
            drawStopIndicator = {}
        )
    }
}
