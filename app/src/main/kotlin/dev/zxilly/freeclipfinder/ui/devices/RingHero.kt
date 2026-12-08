@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.zxilly.freeclipfinder.ui.devices

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import dev.zxilly.freeclipfinder.R
import dev.zxilly.freeclipfinder.ui.components.FinderIcon
import dev.zxilly.freeclipfinder.ui.components.FinderLoading
import dev.zxilly.freeclipfinder.ui.theme.LocalFinderColors
import dev.zxilly.freeclipfinder.ui.theme.LocalReducedMotion
import dev.zxilly.freeclipfinder.ui.theme.acousticGlow
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun RingHero(label: String, ringing: Boolean, sending: Boolean, enabled: Boolean, compact: Boolean, cooldown: Int?, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalFinderColors.current
    val reduced = LocalReducedMotion.current
    val motion = MaterialTheme.motionScheme
    val progress by animateFloatAsState(if (ringing) 1f else 0f, if (reduced) snap() else motion.defaultSpatialSpec(), label = "ring silhouette")
    val foreground by animateColorAsState(if (ringing) colors.onError else colors.onPrimary, if (reduced) snap() else motion.defaultEffectsSpec(), label = "ring foreground")
    val background by animateColorAsState(if (ringing) colors.error else colors.primary, if (reduced) snap() else motion.defaultEffectsSpec(), label = "ring surface")
    val inside by animateColorAsState(
        if (ringing) colors.error.copy(alpha = if (palette.dark) 0.36f else 0.24f) else colors.primary.copy(alpha = if (palette.dark) 0.30f else 0.18f),
        if (reduced) snap() else motion.defaultEffectsSpec(),
        label = "ring halo"
    )
    val outside by animateColorAsState(
        if (ringing) palette.warning.copy(alpha = 0.10f) else colors.tertiary.copy(alpha = if (palette.dark) 0.16f else 0.10f),
        if (reduced) snap() else motion.defaultEffectsSpec(),
        label = "ring halo edge"
    )
    val morph = remember { Morph(MaterialShapes.Circle, MaterialShapes.SoftBurst) }
    val largeText = LocalDensity.current.fontScale >= 1.5f
    val diameter = (if (compact) 96.dp else 120.dp) + 8.dp * progress.coerceIn(0f, 1f)
    val outer = if (compact) 122.dp else 152.dp
    val stroke = Stroke(with(LocalDensity.current) { 4.dp.toPx() })
    val rotation = if (ringing && !reduced) {
        val loop = rememberInfiniteTransition(label = "ring rotation")
        val angle by loop.animateFloat(0f, 360f, infiniteRepeatable(tween(18_000, easing = LinearEasing)), label = "ring angle")
        angle
    } else {
        0f
    }
    val shape = remember(morph, progress, rotation) { ringShape(morph, progress, rotation) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().heightIn(min = outer + 8.dp).acousticGlow(136.dp, inside, outside), contentAlignment = Alignment.Center) {
            if (ringing) {
                if (!reduced) RingPulses(outer)
                if (cooldown != null) {
                    CircularWavyProgressIndicator(
                        progress = { (cooldown / 30f).coerceIn(0f, 1f) },
                        modifier = Modifier.size(outer), color = colors.error, trackColor = colors.errorContainer,
                        stroke = stroke, trackStroke = stroke, amplitude = { if (reduced) 0f else 1f },
                        wavelength = 20.dp, waveSpeed = if (reduced) 0.dp else 16.dp
                    )
                } else if (!reduced) {
                    CircularWavyProgressIndicator(
                        Modifier.size(outer),
                        color = colors.error,
                        trackColor = colors.errorContainer,
                        stroke = stroke,
                        trackStroke = stroke,
                        wavelength = 20.dp,
                        waveSpeed = 16.dp
                    )
                }
            } else {
                Canvas(Modifier.size(outer - 8.dp)) {
                    drawCircle(colors.outlineVariant, radius = size.minDimension / 2f - 1.dp.toPx(), style = Stroke(1.dp.toPx()))
                }
            }
            Surface(
                onClick = click,
                enabled = enabled && !sending,
                modifier = Modifier.width(diameter).heightIn(min = diameter).semantics { contentDescription = label },
                shape = shape,
                color = background,
                contentColor = foreground,
                border = if (ringing && reduced) BorderStroke(2.dp, colors.onError) else null
            ) {
                Box(Modifier.heightIn(min = diameter), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (sending) {
                            FinderLoading(stringResource(R.string.loading), 32.dp, color = foreground)
                        } else {
                            FinderIcon(
                                if (ringing) R.drawable.finder_stop else R.drawable.finder_bell,
                                modifier = Modifier.size(if (compact) 30.dp else 36.dp)
                            )
                        }
                        if (!largeText && !sending) {
                            Text(
                                label,
                                Modifier.width(diameter - 18.dp),
                                style = MaterialTheme.typography.labelLargeEmphasized,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
        if (largeText) Text(label, style = MaterialTheme.typography.titleLargeEmphasized, textAlign = TextAlign.Center)
    }
}

@Composable
private fun RingPulses(size: androidx.compose.ui.unit.Dp) {
    val color = MaterialTheme.colorScheme.error
    val loop = rememberInfiniteTransition(label = "ring pulses")
    val phase by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(2_200, easing = FastOutSlowInEasing)), label = "ring pulse phase")
    Canvas(Modifier.size(size + 22.dp)) {
        for (offset in listOf(0f, 0.5f)) {
            val progress = (phase + offset) % 1f
            val radius = this.size.minDimension * (0.38f + progress * 0.11f)
            drawCircle(color.copy(alpha = (1 - progress) * 0.45f), radius, style = Stroke(1.5.dp.toPx()))
        }
    }
}

private fun ringShape(morph: Morph, progress: Float, rotation: Float): Shape = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val curves = morph.asCubics(progress.coerceIn(0f, 1f))
        val path = Path()
        val radians = rotation * Math.PI.toFloat() / 180f
        val sine = sin(radians)
        val cosine = cos(radians)
        fun x(px: Float, py: Float) = ((px - 0.5f) * cosine - (py - 0.5f) * sine + 0.5f) * size.width
        fun y(px: Float, py: Float) = ((px - 0.5f) * sine + (py - 0.5f) * cosine + 0.5f) * size.height
        val first = curves.first()
        path.moveTo(x(first.anchor0X, first.anchor0Y), y(first.anchor0X, first.anchor0Y))
        curves.forEach {
            path.cubicTo(
                x(it.control0X, it.control0Y),
                y(it.control0X, it.control0Y),
                x(it.control1X, it.control1Y),
                y(it.control1X, it.control1Y),
                x(it.anchor1X, it.anchor1Y),
                y(it.anchor1X, it.anchor1Y)
            )
        }
        path.close()
        return Outline.Generic(path)
    }
}
