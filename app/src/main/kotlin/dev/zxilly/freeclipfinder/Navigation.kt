@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.zxilly.freeclipfinder

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import dev.zxilly.freeclipfinder.data.FinderSession
import dev.zxilly.freeclipfinder.ui.bind.BindScreen
import dev.zxilly.freeclipfinder.ui.bind.BindViewModel
import dev.zxilly.freeclipfinder.ui.components.FinderLoading
import dev.zxilly.freeclipfinder.ui.devices.DeviceDetailScreen
import dev.zxilly.freeclipfinder.ui.devices.DeviceListScreen
import dev.zxilly.freeclipfinder.ui.devices.DevicesViewModel
import dev.zxilly.freeclipfinder.ui.login.LoginScreen
import dev.zxilly.freeclipfinder.ui.login.LoginViewModel
import dev.zxilly.freeclipfinder.ui.settings.SettingsScreen
import dev.zxilly.freeclipfinder.ui.settings.SettingsViewModel
import dev.zxilly.freeclipfinder.ui.theme.LocalReducedMotion

@Composable
fun MainNavigation(session: FinderSession, login: LoginViewModel, devices: DevicesViewModel, bind: BindViewModel, settings: SettingsViewModel) {
    val ui by session.state.collectAsStateWithLifecycle()
    val signedIn = ui.signedIn
    if (signedIn == null) {
        SplashLoading()
        return
    }
    MainNavHost(signedIn, login, devices, bind, settings)
}

@Composable
private fun MainNavHost(
    signedIn: Boolean,
    login: LoginViewModel,
    devices: DevicesViewModel,
    bind: BindViewModel,
    settings: SettingsViewModel
) {
    val expectedRoot = if (signedIn) Devices else Login
    val backStack = rememberNavBackStack(expectedRoot)
    val reduced = LocalReducedMotion.current
    val motion = MaterialTheme.motionScheme
    LaunchedEffect(expectedRoot) {
        if (backStack.firstOrNull() != expectedRoot) {
            backStack.clear()
            backStack.add(expectedRoot)
        }
    }
    if (backStack.firstOrNull() != expectedRoot) {
        SplashLoading()
        return
    }
    val destination = backStack.lastOrNull()
    if (signedIn && (destination == Devices || destination is DeviceDetail)) {
        LifecycleStartEffect(devices) {
            devices.setVisible(true)
            onStopOrDispose { devices.setVisible(false) }
        }
        DisposableEffect(devices, destination) {
            devices.selectDetail((destination as? DeviceDetail)?.key)
            onDispose { devices.selectDetail(null) }
        }
    }
    val back: () -> Unit = { if (backStack.size > 1) backStack.removeAt(backStack.lastIndex) }
    val openSettings: () -> Unit = {
        if (backStack.lastOrNull() != Settings) backStack.add(Settings)
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        NavDisplay(
            backStack = backStack,
            onBack = back,
            transitionSpec = {
                if (reduced) {
                    fadeIn(tween(150)) togetherWith fadeOut(tween(120))
                } else {
                    (fadeIn(motion.fastEffectsSpec()) + slideInHorizontally(motion.defaultSpatialSpec()) { it * 12 / 100 }) togetherWith
                        (fadeOut(motion.fastEffectsSpec()) + slideOutHorizontally(motion.defaultSpatialSpec()) { -it * 12 / 100 })
                }
            },
            popTransitionSpec = {
                if (reduced) {
                    fadeIn(tween(150)) togetherWith fadeOut(tween(120))
                } else {
                    (fadeIn(motion.fastEffectsSpec()) + slideInHorizontally(motion.defaultSpatialSpec()) { -it * 12 / 100 }) togetherWith
                        (fadeOut(motion.fastEffectsSpec()) + slideOutHorizontally(motion.defaultSpatialSpec()) { it * 12 / 100 })
                }
            },
            entryProvider = entryProvider {
                entry<Login> { LoginScreen(login, openSettings) }
                entry<Devices> {
                    val deviceUi by devices.ui.collectAsStateWithLifecycle()
                    DeviceListScreen(deviceUi, devices, openSettings, { backStack.add(Bind) }) { backStack.add(DeviceDetail(it.key)) }
                }
                entry<DeviceDetail> { destination ->
                    val deviceUi by devices.ui.collectAsStateWithLifecycle()
                    DeviceDetailScreen(
                        deviceUi.devices.firstOrNull { it.key == destination.key },
                        deviceUi.details[destination.key],
                        deviceUi.list,
                        devices,
                        back,
                        openSettings
                    )
                }
                entry<Bind> { BindScreen(bind, back) }
                entry<Settings> { SettingsScreen(settings, back) }
            }
        )
    }
}

@Composable
private fun SplashLoading() {
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center
    ) {
        FinderLoading(stringResource(R.string.loading), 48.dp)
    }
}
