package dev.zxilly.freeclipfinder

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable data object Login : NavKey

@Serializable data object BrowserLogin : NavKey

@Serializable data object Devices : NavKey

@Serializable data class DeviceDetail(val key: String) : NavKey

@Serializable data object Bind : NavKey

@Serializable data object Settings : NavKey
