package dev.zxilly.freeclipfinder.ui.theme

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp

internal fun Modifier.acousticGlow(radius: Dp, inner: Color, middle: Color, anchor: Offset = Offset(0.5f, 0.5f)): Modifier = drawBehind {
    val center = Offset(size.width * anchor.x, size.height * anchor.y)
    val brush = Brush.radialGradient(0f to inner, 0.55f to middle, 1f to Color.Transparent, center = center, radius = radius.toPx())
    drawCircle(brush, radius = radius.toPx(), center = center)
}
