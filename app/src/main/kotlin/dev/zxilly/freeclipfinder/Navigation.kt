@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.zxilly.freeclipfinder

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import dev.zxilly.freeclipfinder.ui.login.BrowserLoginScreen
import dev.zxilly.freeclipfinder.ui.login.LoginScreen
import dev.zxilly.freeclipfinder.ui.login.LoginViewModel
import dev.zxilly.freeclipfinder.ui.settings.SettingsScreen
import dev.zxilly.freeclipfinder.ui.settings.SettingsViewModel
import dev.zxilly.freeclipfinder.ui.theme.LocalReducedMotion
import kotlinx.coroutines.launch

@Composable
fun MainNavigation(session: FinderSession, login: LoginViewModel, devices: DevicesViewModel, bind: BindViewModel, settings: SettingsViewModel) {
    val ui by session.state.collectAsStateWithLifecycle()
    val backStack = rememberNavBackStack(Login)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val reduced = LocalReducedMotion.current
    val motion = MaterialTheme.motionScheme
    LaunchedEffect(ui.signedIn) {
        val known = ui.signedIn ?: return@LaunchedEffect
        val root = if (known) Devices else Login
        if (backStack.firstOrNull() != root) {
            backStack.clear()
            backStack.add(root)
        }
    }
    if (ui.signedIn == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { FinderLoading(stringResource(R.string.loading), 48.dp) }
        return
    }
    if (backStack.isEmpty()) return
    val back: () -> Unit = { if (backStack.size > 1) backStack.removeAt(backStack.lastIndex) }
    val openSettings: () -> Unit = { backStack.add(Settings) }
    val openBrowser: () -> Unit = { if (backStack.lastOrNull() != BrowserLogin) backStack.add(BrowserLogin) }

    Box(Modifier.fillMaxSize()) {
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
                entry<Login> { LoginScreen(login, openSettings, openBrowser) }
                entry<BrowserLogin> {
                    BrowserLoginScreen(
                        onCookie = { cookie ->
                            back()
                            login.importBrowserCookie(cookie)
                        },
                        onLeave = { message ->
                            back()
                            scope.launch {
                                val result = snackbar.showSnackbar(resources.getString(message), resources.getString(R.string.login_browser_retry), withDismissAction = true)
                                if (result == SnackbarResult.ActionPerformed) openBrowser()
                            }
                        }
                    )
                }
                entry<Devices> {
                    val deviceUi by devices.ui.collectAsStateWithLifecycle()
                    DeviceListScreen(deviceUi, devices, openSettings, { backStack.add(Bind) }) { backStack.add(DeviceDetail(it.key)) }
                }
                entry<DeviceDetail> { destination ->
                    val deviceUi by devices.ui.collectAsStateWithLifecycle()
                    DeviceDetailScreen(deviceUi.devices.firstOrNull { it.key == destination.key }, deviceUi.details[destination.key], devices, back)
                }
                entry<Bind> { BindScreen(bind, back) }
                entry<Settings> { SettingsScreen(settings, back, openBrowser) }
            }
        )
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp))
    }
}
