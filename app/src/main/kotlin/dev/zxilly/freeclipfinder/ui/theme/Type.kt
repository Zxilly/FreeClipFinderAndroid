package dev.zxilly.freeclipfinder.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

internal fun finderTypography(chinese: Boolean): Typography {
    val tracking = if (chinese) 0.sp else (-0.25).sp
    return Typography(
        displaySmallEmphasized = finderStyle(36, 44, if (chinese) FontWeight.SemiBold else FontWeight.Bold, tabular = true, tracking = tracking),
        headlineLargeEmphasized = finderStyle(32, 40, FontWeight.SemiBold, tracking = tracking),
        headlineMediumEmphasized = finderStyle(28, 36, FontWeight.SemiBold, tracking = tracking),
        headlineSmallEmphasized = finderStyle(24, 32, FontWeight.SemiBold, tabular = true, tracking = tracking),
        titleLargeEmphasized = finderStyle(22, 28, FontWeight.SemiBold),
        titleLarge = finderStyle(22, 28, FontWeight.Normal),
        titleMediumEmphasized = finderStyle(16, 24, FontWeight.SemiBold),
        titleMedium = finderStyle(16, 24, FontWeight.Medium),
        titleSmallEmphasized = finderStyle(14, 20, FontWeight.SemiBold),
        bodyLarge = finderStyle(16, 24, FontWeight.Normal),
        bodyMedium = finderStyle(14, 20, FontWeight.Normal),
        bodySmall = finderStyle(12, 16, FontWeight.Normal, tabular = true),
        labelLargeEmphasized = finderStyle(14, 20, FontWeight.SemiBold),
        labelLarge = finderStyle(14, 20, FontWeight.Medium),
        labelMediumEmphasized = finderStyle(12, 16, FontWeight.SemiBold, tabular = true),
        labelSmall = finderStyle(11, 16, FontWeight.Medium)
    )
}

private fun finderStyle(size: Int, height: Int, weight: FontWeight, tabular: Boolean = false, tracking: TextUnit = 0.sp) = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontSize = size.sp,
    lineHeight = height.sp,
    fontWeight = weight,
    letterSpacing = tracking,
    fontFeatureSettings = if (tabular) "tnum" else null
)
