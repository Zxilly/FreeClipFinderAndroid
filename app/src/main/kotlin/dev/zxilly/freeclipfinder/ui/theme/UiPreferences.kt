package dev.zxilly.freeclipfinder.ui.theme

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.core.content.edit
import java.util.Locale

internal enum class ThemeMode { SYSTEM, LIGHT, DARK }
internal enum class UiLanguage(val code: String) { SYSTEM(""), CHINESE("zh"), ENGLISH("en") }
internal enum class MapApp(val packageName: String?) { SYSTEM(null), AMAP("com.autonavi.minimap"), GOOGLE("com.google.android.apps.maps") }

internal class UiPreferences(context: Context) {
    private val storage = context.applicationContext.getSharedPreferences("finder.appearance", Context.MODE_PRIVATE)
    var theme by mutableStateOf(read("theme", ThemeMode.SYSTEM))
        private set
    var language by mutableStateOf(read("language", UiLanguage.SYSTEM))
        private set
    var map by mutableStateOf(read("map", MapApp.SYSTEM))
        private set
    var confirmRing by mutableStateOf(storage.getBoolean("confirmRing", true))
        private set

    fun changeTheme(value: ThemeMode) {
        theme = value
        storage.edit { putString("theme", value.name) }
    }
    fun changeLanguage(value: UiLanguage) {
        language = value
        storage.edit { putString("language", value.name) }
    }
    fun changeMap(value: MapApp) {
        map = value
        storage.edit { putString("map", value.name) }
    }
    fun changeConfirmation(value: Boolean) {
        confirmRing = value
        storage.edit { putBoolean("confirmRing", value) }
    }

    private inline fun <reified E : Enum<E>> read(key: String, default: E): E = enumValues<E>().firstOrNull { it.name == storage.getString(key, null) } ?: default
}

internal val LocalUiPreferences = staticCompositionLocalOf<UiPreferences> { error("Missing UI preferences") }

@Composable
internal fun ProvideUiPreferences(preferences: UiPreferences, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val current = LocalConfiguration.current
    val language = preferences.language
    val localized = remember(context, current, language) {
        if (language == UiLanguage.SYSTEM) {
            context
        } else {
            ContextThemeWrapper(context, context.theme).apply {
                applyOverrideConfiguration(Configuration(current).apply { setLocale(Locale.forLanguageTag(language.code)) })
            }
        }
    }
    val config = if (language == UiLanguage.SYSTEM) current else localized.resources.configuration
    CompositionLocalProvider(
        LocalContext provides localized,
        LocalConfiguration provides config,
        // Dialogs and sheets have their own window context. Keep their string
        // resources on the language selected in the app.
        LocalResources provides localized.resources,
        LocalUiPreferences provides preferences,
        content = content
    )
}
