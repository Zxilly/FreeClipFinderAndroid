package com.example.freeclipfinder.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.example.freeclipfinder.R
import com.example.freeclipfinder.ble.*
import com.example.freeclipfinder.protocol.*
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Page(title: String, back: (() -> Unit)? = null, action: @Composable RowScope.() -> Unit = {},
  content: @Composable (PaddingValues) -> Unit,
) {
  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(title, fontWeight = FontWeight.SemiBold) },
        navigationIcon = { if (back != null) TextButton(onClick = back) { Text(stringResource(R.string.back)) } },
        actions = action,
      )
    },
    content = content,
  )
}

@Composable
private fun Content(insets: PaddingValues, children: @Composable ColumnScope.() -> Unit) {
  Column(Modifier.fillMaxSize().padding(insets).imePadding().verticalScroll(rememberScrollState())
    .padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = children)
}

@Composable
private fun Panel(children: @Composable ColumnScope.() -> Unit) {
  OutlinedCard(Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = children)
  }
}

@Composable
private fun Feedback(state: UiState<*>, done: Int? = null) {
  when (state) {
    UiState.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
    is UiState.Error -> Text(errorText(state.error), color = MaterialTheme.colorScheme.error)
    is UiState.Data -> if (done != null) Text(stringResource(done), color = MaterialTheme.colorScheme.primary)
    UiState.Idle -> Unit
  }
}

@Composable
private fun errorText(error: ProtocolException): String {
  val message = when (error.code) {
    "KEY_ROLL_MATERIAL_REQUIRED" -> R.string.error_key_roll_material
    "LOGIN_INPUT" -> R.string.error_login_input
    "TOKEN_REQUIRED" -> R.string.error_token_required
    "REFRESH_INPUT" -> R.string.error_refresh_input
    "PERMISSION_REQUIRED" -> R.string.error_permission
    else -> if (error.code.startsWith("BLE_UNPAIR_")) R.string.error_unpair_nearby else when (error.problem) {
      Problem.LOGIN -> R.string.error_login
      Problem.REAUTH -> R.string.error_session
      Problem.VERIFICATION -> R.string.error_verification
      Problem.THROTTLED -> R.string.error_throttled
      Problem.ACCOUNT -> R.string.error_account
      Problem.TOKEN -> R.string.error_token
      Problem.ACCESS -> R.string.error_access
      Problem.MISSING -> R.string.error_missing
      Problem.OWNED -> R.string.error_owned
      Problem.NETWORK -> R.string.error_network
      Problem.OFFLINE -> R.string.error_offline
      Problem.FORMAT -> R.string.error_format
      Problem.PROTOCOL -> R.string.error_protocol
    }
  }
  val headline = stringResource(R.string.error_code, stringResource(message), error.code)
  return if (error.detail.isNullOrBlank()) headline else "$headline\n" + error.detail
}

@Composable
private fun SecretField(value: String, onChange: (String) -> Unit, label: Int, enabled: Boolean) {
  OutlinedTextField(value, onChange, label = { Text(stringResource(label)) }, modifier = Modifier.fillMaxWidth(),
    enabled = enabled, singleLine = true, visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
}

@Composable
fun LoginScreen(ui: FinderUi, model: FinderViewModel, settings: () -> Unit) {
  var mode by remember(ui.cookieMode) { mutableStateOf(ui.cookieMode) }
  var account by remember(ui.account) { mutableStateOf(ui.account) }
  var password by remember { mutableStateOf("") }
  var cookie by remember { mutableStateOf("") }
  val busy = ui.login is UiState.Loading
  Page(stringResource(R.string.app_name), action = {
    TextButton(onClick = settings, enabled = !busy) { Text(stringResource(R.string.settings_title)) }
  }) { padding ->
    Content(padding) {
      Text(stringResource(R.string.login_title), style = MaterialTheme.typography.headlineMedium)
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!mode, { mode = false }, { Text(stringResource(R.string.login_account_mode)) }, enabled = !busy)
        FilterChip(mode, { mode = true }, { Text(stringResource(R.string.login_cookie_mode)) }, enabled = !busy)
      }
      if (mode) {
        SecretField(cookie, { cookie = it }, R.string.cookie_label, !busy)
        Button(onClick = { model.paste(cookie); cookie = "" }, enabled = cookie.isNotBlank() && !busy) {
          Text(stringResource(R.string.login_use_cookie))
        }
      } else {
        OutlinedTextField(account, { account = it }, label = { Text(stringResource(R.string.account_label)) },
          modifier = Modifier.fillMaxWidth(), enabled = !busy, singleLine = true)
        SecretField(password, { password = it }, R.string.password_label, !busy)
        Button(onClick = { model.login(account, password); password = "" }, enabled = account.isNotBlank() && password.isNotBlank() && !busy) {
          Text(stringResource(R.string.login_submit))
        }
      }
      Feedback(ui.login)
    }
  }
  if (ui.sites.isNotEmpty()) AlertDialog(
    onDismissRequest = model::cancelSite,
    title = { Text(stringResource(R.string.login_site_title)) },
    text = {
      Column(Modifier.heightIn(max = 290.dp).verticalScroll(rememberScrollState())) {
        ui.sites.forEach { choice ->
          OutlinedButton(onClick = { model.selectSite(choice) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.login_site, choice.siteId, choice.loginId))
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = model::cancelSite) { Text(stringResource(R.string.cancel)) } },
  )
}

@Composable
fun DeviceListScreen(ui: FinderUi, refresh: () -> Unit, settings: () -> Unit, bind: () -> Unit, detail: (DeviceEntry) -> Unit) {
  Page(stringResource(R.string.devices_title), action = {
    TextButton(onClick = settings) { Text(stringResource(R.string.settings_title)) }
  }) { padding ->
    LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(20.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)) {
      item {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Button(onClick = bind) { Text(stringResource(R.string.bind_title)) }
          OutlinedButton(onClick = refresh, enabled = ui.list !is UiState.Loading) { Text(stringResource(R.string.refresh)) }
        }
        Feedback(ui.list)
      }
      for (group in DeviceGroup.entries) {
        val entries = ui.devices.filter { it.group == group }
        item {
          Text(stringResource(when (group) {
            DeviceGroup.OWNED -> R.string.group_owned
            DeviceGroup.SHARED -> R.string.group_shared
            DeviceGroup.TAG -> R.string.group_tags
          }), style = MaterialTheme.typography.titleLarge)
          if (entries.isEmpty() && ui.list is UiState.Data) Text(stringResource(R.string.empty_group))
        }
        items(entries, key = { it.key }) { entry ->
          val location = ui.details[entry.key]?.latestLocation ?: LocationResult.parse(entry.device.locateResult)
          Panel {
            Text(entry.device.displayName, style = MaterialTheme.typography.titleMedium)
            if (entry.device.model.isNotBlank()) Text(entry.device.model)
            Batteries(entry, location, bars = false)
            Text(stringResource(when {
              location.stale -> R.string.location_stale
              location.positions.isNotEmpty() -> R.string.location_available
              else -> R.string.location_empty
            }), color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { detail(entry) }) { Text(stringResource(R.string.details)) }
          }
        }
      }
    }
  }
}

@Composable
private fun Batteries(entry: DeviceEntry, result: LocationResult, bars: Boolean) {
  val parts = if (entry.device.peripheralType == "1") listOf("0", "1", "2") else result.components.map { it.id }
  for (id in parts) {
    val part = result.components.firstOrNull { it.id == id }
    val label = stringResource(when (id) {
      "0" -> R.string.battery_case
      "1" -> R.string.battery_left
      "2" -> R.string.battery_right
      else -> R.string.battery_part
    })
    BatteryLine(label, part?.battery, bars)
  }
  result.battery?.let { BatteryLine(stringResource(R.string.battery_device), Battery(it, false), bars) }
}

@Composable
private fun BatteryLine(label: String, battery: Battery?, bars: Boolean) {
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(label, modifier = Modifier.weight(1f))
    Text(when {
      battery == null -> stringResource(R.string.unknown)
      battery.charging -> stringResource(R.string.battery_charging, battery.percentage)
      else -> stringResource(R.string.battery_percent, battery.percentage)
    })
  }
  if (battery != null && bars) LinearProgressIndicator(progress = { battery.percentage / 100f }, modifier = Modifier.fillMaxWidth())
}

@Composable
fun DeviceDetailScreen(entry: DeviceEntry?, detail: DetailUi?, model: FinderViewModel, back: () -> Unit) {
  val state = detail ?: DetailUi()
  var unpair by remember(entry?.key) { mutableStateOf<String?>(null) }
  val permission = rememberBlePermission()
  LaunchedEffect(entry?.key) { if (entry != null) model.loadDetail(entry) }

  Page(entry?.device?.displayName ?: stringResource(R.string.details), back) { padding ->
    Content(padding) {
      if (entry == null) {
        Text(stringResource(R.string.error_missing))
        return@Content
      }
      val result = state.latestLocation ?: LocationResult.parse(entry.device.locateResult)
      Panel {
        if (entry.device.model.isNotBlank()) Text(stringResource(R.string.device_model, entry.device.model))
        if (entry.device.firmware.isNotBlank()) Text(stringResource(R.string.device_firmware, entry.device.firmware))
        if (entry.device.sn.isNotBlank()) SelectionContainer { Text(stringResource(R.string.device_serial, entry.device.sn)) }
        Batteries(entry, result, bars = true)
      }
      Panel {
        Text(stringResource(R.string.location_title), style = MaterialTheme.typography.titleLarge)
        if (result.stale) Text(stringResource(R.string.location_stale), color = MaterialTheme.colorScheme.tertiary)
        if (result.positions.isEmpty()) Text(stringResource(R.string.location_empty))
        result.positions.forEach { position -> PositionLine(position) }
        Feedback(state.location)
        OutlinedButton(onClick = { model.locate(entry) }, enabled = state.location !is UiState.Loading) {
          Text(stringResource(R.string.location_refresh))
        }
      }
      if (entry.device.canBell || state.keyNames.isNotEmpty()) Panel {
        Text(stringResource(R.string.ring_title), style = MaterialTheme.typography.titleLarge)
        val busy = state.actions is UiState.Loading
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          if (entry.device.canBell) {
            Button(onClick = { model.ring(entry, stop = false, near = false) }, enabled = !busy && state.cooldown == 0) {
              Text(if (state.cooldown > 0) stringResource(R.string.ring_cooldown, state.cooldown) else stringResource(R.string.ring_cloud))
            }
          }
          if (entry.canStopBell) {
            OutlinedButton(onClick = { model.ring(entry, stop = true, near = false) }, enabled = !busy) { Text(stringResource(R.string.ring_cloud_stop)) }
          }
          if (state.keyNames.isNotEmpty()) {
            Button(onClick = { permission.request { model.ring(entry, stop = false, near = true) } }, enabled = !busy) {
              Text(stringResource(R.string.ring_near))
            }
            OutlinedButton(onClick = { permission.request { model.ring(entry, stop = true, near = true) } }, enabled = !busy) {
              Text(stringResource(R.string.ring_near_stop))
            }
          }
        }
      }
      if (state.keyNames.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        state.keyNames.forEach { (fid, name) ->
          OutlinedButton(onClick = { unpair = fid }, enabled = state.actions !is UiState.Loading) {
            Text(stringResource(R.string.unpair_device, name.ifBlank { fid }))
          }
        }
      }
      Feedback(state.actions)
      if (permission.denied) Text(stringResource(R.string.permission_ble), color = MaterialTheme.colorScheme.error)
      unpair?.let { fid ->
        var nearby by remember(fid) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { unpair = null }, title = { Text(stringResource(R.string.unpair_title)) },
          text = { Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(nearby, onCheckedChange = { nearby = it })
            Text(stringResource(R.string.unpair_nearby))
          } },
          confirmButton = { TextButton(onClick = {
            unpair = null
            if (nearby) permission.request { model.unpair(entry, fid, nearby = true) }
            else model.unpair(entry, fid, nearby = false)
          }) { Text(stringResource(R.string.unpair_confirm)) } },
          dismissButton = { TextButton(onClick = { unpair = null }) { Text(stringResource(R.string.cancel)) } })
      }
    }
  }
}

@Suppress("DEPRECATION")
@Composable
private fun PositionLine(position: Position) {
  val context = LocalContext.current
  val clipboard = LocalClipboardManager.current
  var mapFailed by remember(position) { mutableStateOf(false) }
  var copied by remember(position) { mutableStateOf(false) }
  val wgs = position.wgs84.display()
  SelectionContainer { Text(stringResource(R.string.location_wgs, wgs), style = MaterialTheme.typography.titleMedium) }
  Text(stringResource(R.string.location_source, when (position.system) {
    CoordinateSystem.WGS84 -> "WGS-84"
    CoordinateSystem.GCJ02 -> "GCJ-02"
    CoordinateSystem.BD09 -> "BD-09"
  }))
  position.accuracy?.let { Text(stringResource(R.string.location_accuracy, it)) }
  position.time?.let { Text(stringResource(R.string.location_time, DateFormat.getDateTimeInstance().format(Date(it)))) }
  FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedButton(onClick = {
      val geo = ("geo:" + position.gcj02.display()).toUri()
      try {
        context.startActivity(Intent(Intent.ACTION_VIEW, geo))
        mapFailed = false
      } catch (_: ActivityNotFoundException) {
        mapFailed = true
      }
    }) { Text(stringResource(R.string.location_map)) }
    TextButton(onClick = {
      val original = position.original
      clipboard.setText(AnnotatedString(original.latitude.toString() + "," + original.longitude))
      copied = true
    }) {
      Text(stringResource(if (copied) R.string.location_copied else R.string.location_copy))
    }
  }
  if (mapFailed) Text(stringResource(R.string.error_map), color = MaterialTheme.colorScheme.error)
}

private fun Point.display() = String.format(Locale.ROOT, "%.6f,%.6f", latitude, longitude)

@Composable
fun BindScreen(ui: FinderUi, state: BindingState, model: FinderViewModel, back: () -> Unit) {
  val permission = rememberBlePermission()
  var pending by remember { mutableStateOf<Earbud?>(null) }
  val context = LocalContext.current
  val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    pending?.let(model::bind)
    pending = null
  }
  val running = state is BindingState.Running
  DisposableEffect(Unit) { onDispose { model.stopScan() } }
  Page(stringResource(R.string.bind_title), back) { padding ->
    Content(padding) {
      Button(onClick = { permission.request(model::scan) }, enabled = !running && ui.scan !is UiState.Loading) {
        Text(stringResource(R.string.bind_scan))
      }
      Feedback(ui.scan)
      if (ui.earbuds.isEmpty() && ui.scan is UiState.Data) Text(stringResource(R.string.bind_empty))
      if (permission.denied) Text(stringResource(R.string.permission_ble), color = MaterialTheme.colorScheme.error)
      ui.earbuds.forEach { earbud ->
        Panel {
          Text(earbud.name, style = MaterialTheme.typography.titleMedium)
          Text(earbud.address)
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.bind_rssi, earbud.rssi), modifier = Modifier.weight(1f))
            OutlinedButton(enabled = !running, onClick = {
              permission.request {
                if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                  pending = earbud
                  notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else model.bind(earbud)
              }
            }) { Text(stringResource(R.string.bind_connect)) }
          }
        }
      }
      val current = when (state) {
        BindingState.Idle -> null
        is BindingState.Running -> state.step
        is BindingState.Failed -> state.step
        is BindingState.Complete -> BindingStep.COMPLETE
      }
      if (current != null) Panel {
        for (step in BindingStep.entries) {
          val label = stringResource(when (step) {
            BindingStep.CONNECT -> R.string.bind_connect
            BindingStep.C0 -> R.string.bind_c0
            BindingStep.REGISTER -> R.string.bind_register
            BindingStep.KEY_ROLL -> R.string.bind_key_roll
            BindingStep.COMPLETE -> R.string.bind_complete
          })
          Text(label, color = if (step == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (step == current) FontWeight.Bold else FontWeight.Normal)
        }
        if (state is BindingState.Running) {
          LinearProgressIndicator(Modifier.fillMaxWidth())
          TextButton(onClick = model::cancelBinding) { Text(stringResource(R.string.cancel)) }
        }
        if (state is BindingState.Failed) Text(errorText(asProtocol(state.error)), color = MaterialTheme.colorScheme.error)
        if (state is BindingState.Complete) Text(stringResource(R.string.bind_success, state.name))
      }
    }
  }
}

@Composable
private fun rememberBlePermission(): BlePermission {
  var denied by remember { mutableStateOf(false) }
  var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
  val context = LocalContext.current
  val permissions = remember { GattClient.permissions() }
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
    denied = permissions.any { result[it] != true && ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
    if (!denied) pending?.invoke()
    pending = null
  }
  return BlePermission(denied) { action ->
    if (permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) {
      denied = false
      action()
    } else {
      pending = action
      launcher.launch(permissions)
    }
  }
}

private class BlePermission(val denied: Boolean, val request: (() -> Unit) -> Unit)

@Composable
fun SettingsScreen(ui: FinderUi, model: FinderViewModel, back: () -> Unit) {
  var cookie by remember { mutableStateOf("") }
  var token by remember { mutableStateOf("") }
  var refresh by remember(ui.refresh) { mutableStateOf(ui.refresh.toString()) }
  val busy = ui.preferences is UiState.Loading || ui.login is UiState.Loading
  Page(stringResource(R.string.settings_title), back) { padding ->
    Content(padding) {
      Panel {
        Text(stringResource(R.string.settings_session), style = MaterialTheme.typography.titleLarge)
        Text(if (ui.signedIn == true) stringResource(R.string.session_remaining, (ui.remaining + 3_599_999) / 3_600_000)
          else stringResource(R.string.session_inactive))
        SecretField(cookie, { cookie = it }, R.string.cookie_label, !busy)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Button(onClick = { model.paste(cookie); cookie = "" }, enabled = !busy && cookie.isNotBlank()) { Text(stringResource(R.string.login_use_cookie)) }
          if (ui.signedIn == true) OutlinedButton(onClick = model::logout, enabled = !busy) { Text(stringResource(R.string.session_login_again)) }
        }
        Feedback(ui.login, R.string.settings_saved)
      }
      Panel {
        Text(stringResource(R.string.settings_advanced), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(if (ui.hasToken) R.string.token_saved else R.string.token_missing))
        SecretField(token, { token = it }, R.string.token_label, !busy)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Button(onClick = { model.saveToken(token); token = "" }, enabled = !busy && token.isNotBlank()) { Text(stringResource(R.string.save)) }
          if (ui.hasToken) OutlinedButton(onClick = { model.saveToken("") }, enabled = !busy) { Text(stringResource(R.string.token_clear)) }
        }
        OutlinedTextField(refresh, { refresh = it }, modifier = Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
          label = { Text(stringResource(R.string.refresh_interval)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        OutlinedButton(onClick = { model.saveRefresh(refresh.toIntOrNull()) }, enabled = !busy) { Text(stringResource(R.string.refresh_save)) }
        HorizontalDivider()
        Text(stringResource(R.string.fingerprint_device))
        SelectionContainer { Text(ui.deviceId ?: stringResource(R.string.unknown)) }
        OutlinedButton(onClick = model::resetFingerprint, enabled = !busy && ui.deviceId != null) {
          Text(stringResource(R.string.fingerprint_reset))
        }
        Feedback(ui.preferences, R.string.settings_saved)
      }
    }
  }
}
