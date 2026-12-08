package dev.zxilly.freeclipfinder.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

internal val lightFinderScheme = lightColorScheme(
    primary = Color(0xFF1C56D9),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD9E4FF),
    onPrimaryContainer = Color(0xFF001C58),
    secondary = Color(0xFF475A78),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD7E2F4),
    onSecondaryContainer = Color(0xFF10203A),
    tertiary = Color(0xFF006B6E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFC2F0EE),
    onTertiaryContainer = Color(0xFF00282A),
    error = Color(0xFFC82838),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD9),
    onErrorContainer = Color(0xFF540010),
    surface = Color(0xFFF7F9FD),
    background = Color(0xFFF7F9FD),
    onSurface = Color(0xFF121826),
    onBackground = Color(0xFF121826),
    surfaceVariant = Color(0xFFDDE3EF),
    onSurfaceVariant = Color(0xFF424B5E),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F4FA),
    surfaceContainer = Color(0xFFEBF0F7),
    surfaceContainerHigh = Color(0xFFE4EAF4),
    surfaceContainerHighest = Color(0xFFDCE3F0),
    outline = Color(0xFF6E788C),
    outlineVariant = Color(0xFFC4CDDF),
    inverseSurface = Color(0xFF272E3E),
    inverseOnSurface = Color(0xFFEFF3FA),
    inversePrimary = Color(0xFF8FB3FF),
    scrim = Color(0xFF000000),
    surfaceTint = Color(0xFF1C56D9)
)

internal val darkFinderScheme = darkColorScheme(
    primary = Color(0xFF8FB3FF),
    onPrimary = Color(0xFF002770),
    primaryContainer = Color(0xFF1340A8),
    onPrimaryContainer = Color(0xFFDCE7FF),
    secondary = Color(0xFFB0C4E2),
    onSecondary = Color(0xFF1A2D49),
    secondaryContainer = Color(0xFF2B3F5E),
    onSecondaryContainer = Color(0xFFD7E4F8),
    tertiary = Color(0xFF5CE2E6),
    onTertiary = Color(0xFF003538),
    tertiaryContainer = Color(0xFF004E52),
    onTertiaryContainer = Color(0xFFB8F6F8),
    error = Color(0xFFFF898E),
    onError = Color(0xFF5E0012),
    errorContainer = Color(0xFF8C1425),
    onErrorContainer = Color(0xFFFFDAD9),
    surface = Color(0xFF0D111A),
    background = Color(0xFF0D111A),
    onSurface = Color(0xFFE6ECF8),
    onBackground = Color(0xFFE6ECF8),
    surfaceVariant = Color(0xFF263147),
    onSurfaceVariant = Color(0xFFA8B3C9),
    surfaceContainerLowest = Color(0xFF080B12),
    surfaceContainerLow = Color(0xFF131926),
    surfaceContainer = Color(0xFF182030),
    surfaceContainerHigh = Color(0xFF20293D),
    surfaceContainerHighest = Color(0xFF29344C),
    outline = Color(0xFF7A869E),
    outlineVariant = Color(0xFF364259),
    inverseSurface = Color(0xFFE6ECF8),
    inverseOnSurface = Color(0xFF121826),
    inversePrimary = Color(0xFF1C56D9),
    scrim = Color(0xFF000000),
    surfaceTint = Color(0xFF8FB3FF)
)

@Immutable
internal data class FinderColors(
    val dark: Boolean,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val translucentHighlight: Color
) {
    val toolbarAlpha get() = if (dark) 0.82f else 0.88f
}

internal val lightFinderColors = FinderColors(false, Color(0xFF9A5B00), Color(0xFFFFF0D6), Color(0xFF321D00), Color(0x8CFFFFFF))
internal val darkFinderColors = FinderColors(true, Color(0xFFFFBA52), Color(0xFF462A00), Color(0xFFFFDFAD), Color(0x29FFFFFF))
internal val LocalFinderColors = staticCompositionLocalOf { lightFinderColors }
