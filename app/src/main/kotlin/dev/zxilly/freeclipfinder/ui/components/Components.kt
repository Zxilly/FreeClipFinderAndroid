package dev.zxilly.freeclipfinder.ui.components

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.zxilly.freeclipfinder.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(
    title: String,
    back: (() -> Unit)? = null,
    action: @Composable RowScope.() -> Unit = {},
    background: Modifier = Modifier,
    barColor: Color = MaterialTheme.colorScheme.surface,
    navigation: @Composable () -> Unit = {
        if (back != null) IconButton(onClick = back) { FinderIcon(R.drawable.finder_back, stringResource(R.string.back)) }
    },
    content: @Composable (PaddingValues) -> Unit
) {
    Scaffold(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).then(background),
        containerColor = if (barColor == Color.Transparent) Color.Transparent else MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        topBar = {
            TopAppBar(
                title = { Text(title, style = MaterialTheme.typography.titleLargeEmphasized) },
                navigationIcon = navigation,
                actions = action,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = barColor)
            )
        },
        content = content
    )
}

@Composable
fun Content(insets: PaddingValues, children: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(insets).navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = children
    )
}

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    shape: Shape = MaterialTheme.shapes.large,
    children: @Composable ColumnScope.() -> Unit
) {
    Card(modifier.fillMaxWidth(), shape = shape, colors = CardDefaults.cardColors(containerColor = color)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = children)
    }
}

@Composable
fun StatusFeedback(loading: Boolean, error: String?, done: Int?) {
    when {
        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
        error != null -> ErrorBanner(error)
        done != null -> Text(stringResource(done), color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun errorText(code: String, problem: String, detail: String?): String {
    when (code) {
        "LOCATE_TIMEOUT" -> return stringResource(R.string.error_locate_timeout)
        "DEVICES_TIMEOUT" -> return stringResource(R.string.error_devices_timeout)
        "SPP_CONNECT_TIMEOUT", "SPP_REPLY_TIMEOUT" -> return stringResource(R.string.bind_check_failed)
        "GATT_CONNECT_TIMEOUT", "GATT_DISCOVERY_TIMEOUT" -> return stringResource(R.string.bind_connection_timeout)
        "BLE_DISABLED" -> return stringResource(R.string.bind_bluetooth_unavailable)
    }
    val message = when (code) {
        "KEY_ROLL_MATERIAL_REQUIRED" -> R.string.error_key_roll_material

        "LOGIN_INPUT" -> R.string.error_login_input

        "TOKEN_REQUIRED" -> R.string.error_token_required

        "REFRESH_INPUT" -> R.string.error_refresh_input

        "PERMISSION_REQUIRED" -> R.string.error_permission

        "PAIRING_KEY_EMPTY" -> R.string.error_pairing_key_empty

        "QR_KEY_FORMAT" -> R.string.error_qr_key_format

        else -> if (code.startsWith("BLE_UNPAIR_")) {
            R.string.error_unpair_nearby
        } else {
            when (problem) {
                "LOGIN" -> R.string.error_login
                "REAUTH" -> R.string.error_session
                "VERIFICATION" -> R.string.error_verification
                "THROTTLED" -> R.string.error_throttled
                "ACCOUNT" -> R.string.error_account
                "TOKEN" -> R.string.error_token
                "ACCESS" -> R.string.error_access
                "MISSING" -> R.string.error_missing
                "OWNED" -> R.string.error_owned
                "NETWORK" -> R.string.error_network
                "OFFLINE" -> R.string.error_offline
                "FORMAT" -> R.string.error_format
                else -> R.string.error_protocol
            }
        }
    }
    val headline = stringResource(R.string.error_code, stringResource(message), code)
    return if (detail.isNullOrBlank()) headline else "$headline\n" + detail
}

@Composable
fun SecretField(value: String, onChange: (String) -> Unit, label: Int, enabled: Boolean) {
    OutlinedTextField(
        value,
        onChange,
        label = { Text(stringResource(label)) },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
    )
}

@Composable
fun rememberRuntimePermissions(permissions: Array<String>): RuntimePermissions {
    var denied by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        denied = permissions.any { result[it] != true && ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (!denied) pending?.invoke()
        pending = null
    }
    return RuntimePermissions(denied) { action ->
        if (permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) {
            denied = false
            action()
        } else {
            pending = action
            launcher.launch(permissions)
        }
    }
}

class RuntimePermissions(val denied: Boolean, val request: (() -> Unit) -> Unit)
