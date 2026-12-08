package dev.zxilly.freeclipfinder.feature.bind

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zxilly.freeclipfinder.ble.BindingState
import dev.zxilly.freeclipfinder.ble.BindingStep
import dev.zxilly.freeclipfinder.ble.Earbud
import dev.zxilly.freeclipfinder.ble.GattClient
import dev.zxilly.freeclipfinder.ble.R as BleStrings
import dev.zxilly.freeclipfinder.designsystem.Content
import dev.zxilly.freeclipfinder.designsystem.Page
import dev.zxilly.freeclipfinder.designsystem.Panel
import dev.zxilly.freeclipfinder.designsystem.R as DesignStrings
import dev.zxilly.freeclipfinder.designsystem.StatusFeedback
import dev.zxilly.freeclipfinder.designsystem.errorText
import dev.zxilly.freeclipfinder.designsystem.rememberRuntimePermissions
import dev.zxilly.freeclipfinder.model.UiState
import dev.zxilly.freeclipfinder.model.asProtocol

@Composable
fun BindScreen(model: BindViewModel, back: () -> Unit) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val state by model.bindingState.collectAsStateWithLifecycle()
    val permission = rememberRuntimePermissions(remember { GattClient.permissions() })
    var pending by remember { mutableStateOf<Earbud?>(null) }
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pending?.let(model::bind)
        pending = null
    }
    val running = state is BindingState.Running
    DisposableEffect(Unit) { onDispose { model.stopScan() } }
    Page(stringResource(BleStrings.string.bind_title), back) { padding ->
        Content(padding) {
            Button(onClick = { permission.request(model::scan) }, enabled = !running && ui.scan !is UiState.Loading) {
                Text(stringResource(R.string.bind_scan))
            }
            Feedback(ui.scan)
            if (ui.earbuds.isEmpty() && ui.scan is UiState.Data) Text(stringResource(R.string.bind_empty))
            if (permission.denied) Text(stringResource(DesignStrings.string.permission_ble), color = MaterialTheme.colorScheme.error)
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
                                } else {
                                    model.bind(earbud)
                                }
                            }
                        }) { Text(stringResource(BleStrings.string.bind_connect)) }
                    }
                }
            }
            val binding = state
            val current = when (binding) {
                BindingState.Idle -> null
                is BindingState.Running -> binding.step
                is BindingState.Failed -> binding.step
                is BindingState.Complete -> BindingStep.COMPLETE
            }
            if (current != null) {
                Panel {
                    for (step in BindingStep.entries) {
                        val label = stringResource(
                            when (step) {
                                BindingStep.CONNECT -> BleStrings.string.bind_connect
                                BindingStep.C0 -> R.string.bind_c0
                                BindingStep.REGISTER -> R.string.bind_register
                                BindingStep.KEY_ROLL -> R.string.bind_key_roll
                                BindingStep.COMPLETE -> R.string.bind_complete
                            }
                        )
                        Text(
                            label,
                            color = if (step == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (step == current) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                    if (binding is BindingState.Running) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        TextButton(onClick = model::cancelBinding) { Text(stringResource(DesignStrings.string.cancel)) }
                    }
                    if (binding is BindingState.Failed) Feedback(UiState.Error(asProtocol(binding.error)))
                    if (binding is BindingState.Complete) Text(stringResource(R.string.bind_success, binding.name))
                }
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
