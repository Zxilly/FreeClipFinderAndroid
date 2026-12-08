package dev.zxilly.freeclipfinder

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dagger.hilt.android.AndroidEntryPoint
import dev.zxilly.freeclipfinder.data.FinderSession
import dev.zxilly.freeclipfinder.ui.bind.BindViewModel
import dev.zxilly.freeclipfinder.ui.devices.DevicesViewModel
import dev.zxilly.freeclipfinder.ui.login.LoginViewModel
import dev.zxilly.freeclipfinder.ui.settings.SettingsViewModel
import dev.zxilly.freeclipfinder.ui.theme.FreeClipFinderTheme
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var session: FinderSession
    private val login by viewModels<LoginViewModel>()
    private val devices by viewModels<DevicesViewModel>()
    private val bind by viewModels<BindViewModel>()
    private val settings by viewModels<SettingsViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FreeClipFinderTheme { MainNavigation(session, login, devices, bind, settings) }
        }
    }
}
