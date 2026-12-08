package com.example.freeclipfinder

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
import com.example.freeclipfinder.ui.*

@Composable
fun MainNavigation(model: FinderViewModel) {
  val ui by model.ui.collectAsStateWithLifecycle()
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
  NavDisplay(
    backStack = backStack,
    onBack = back,
    entryProvider = entryProvider {
      entry<Login> { LoginScreen(ui, model) { backStack.add(Settings) } }
      entry<Devices> {
        DeviceListScreen(ui, model::refreshDevices, { backStack.add(Settings) }, { backStack.add(Bind) }) {
          backStack.add(DeviceDetail(it.key))
        }
      }
      entry<DeviceDetail> { destination ->
        DeviceDetailScreen(ui.devices.firstOrNull { it.key == destination.key }, ui.details[destination.key], model, back)
      }
      entry<Bind> {
        val binding by model.bindingState.collectAsStateWithLifecycle()
        BindScreen(ui, binding, model, back)
      }
      entry<Settings> { SettingsScreen(ui, model, back) }
    },
  )
}
