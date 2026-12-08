@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.zxilly.freeclipfinder.ui.theme

import android.animation.ValueAnimator
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

internal val LocalReducedMotion = staticCompositionLocalOf { false }

@Composable
fun FreeClipFinderTheme(content: @Composable () -> Unit) {
    val preferences = LocalUiPreferences.current
    val dark = when (preferences.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val reduced = rememberReducedMotion()
    val chinese = LocalConfiguration.current.locales[0].language == "zh"
    val typography = remember(chinese) { finderTypography(chinese) }
    CompositionLocalProvider(
        LocalFinderColors provides if (dark) darkFinderColors else lightFinderColors,
        LocalReducedMotion provides reduced
    ) {
        MaterialExpressiveTheme(
            colorScheme = if (dark) darkFinderScheme else lightFinderScheme,
            motionScheme = if (reduced) MotionScheme.standard() else MotionScheme.expressive(),
            typography = typography,
            shapes = FinderShapes,
            content = content
        )
    }
}

@Composable
private fun rememberReducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun readReduced(): Boolean = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f ||
        (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())

    var reduced by remember(resolver) { mutableStateOf(readReduced()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = readReduced()
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        reduced = readReduced()
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced
}
