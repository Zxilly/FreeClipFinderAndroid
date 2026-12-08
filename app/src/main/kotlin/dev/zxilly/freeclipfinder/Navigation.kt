package dev.zxilly.freeclipfinder

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import dev.zxilly.freeclipfinder.data.FinderSession
import dev.zxilly.freeclipfinder.feature.bind.BindScreen
import dev.zxilly.freeclipfinder.feature.bind.BindViewModel
import dev.zxilly.freeclipfinder.feature.devices.DeviceDetailScreen
import dev.zxilly.freeclipfinder.feature.devices.DeviceListScreen
import dev.zxilly.freeclipfinder.feature.devices.DevicesViewModel
import dev.zxilly.freeclipfinder.feature.login.LoginScreen
import dev.zxilly.freeclipfinder.feature.login.LoginViewModel
import dev.zxilly.freeclipfinder.feature.settings.SettingsScreen
import dev.zxilly.freeclipfinder.feature.settings.SettingsViewModel

@Composable
fun MainNavigation(
    session: FinderSession,
    login: LoginViewModel,
    devices: DevicesViewModel,
    bind: BindViewModel,
    settings: SettingsViewModel
) {
    val ui by session.state.collectAsStateWithLifecycle()
    val backStack = rememberNavBackStack(Login)
    LaunchedEffect(ui.signedIn) {
        val known = ui.signedIn ?: return@LaunchedEffect
        val root = if (known) Devices else Login
        if (backStack.firstOrNull() != root) {
            backStack.clear()
            backStack.add(root)
        }
    }
    if (ui.signedIn == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }

    val back: () -> Unit = { if (backStack.size > 1) backStack.removeAt(backStack.lastIndex) }
    if (backStack.isEmpty()) return
    val openSettings = {
        backStack.add(Settings)
        Unit
    }
    NavDisplay(
        backStack = backStack,
        onBack = back,
        entryProvider = entryProvider {
            entry<Login> { LoginScreen(login, openSettings) }
            entry<Devices> {
                val deviceUi by devices.ui.collectAsStateWithLifecycle()
                DeviceListScreen(deviceUi, devices::refreshDevices, openSettings, { backStack.add(Bind) }) {
                    backStack.add(DeviceDetail(it.key))
                }
            }
            entry<DeviceDetail> { destination ->
                val deviceUi by devices.ui.collectAsStateWithLifecycle()
                DeviceDetailScreen(deviceUi.devices.firstOrNull { it.key == destination.key }, deviceUi.details[destination.key], devices, back)
            }
            entry<Bind> { BindScreen(bind, back) }
            entry<Settings> { SettingsScreen(settings, back) }
        }
    )
}
