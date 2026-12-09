@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.zxilly.freeclipfinder.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.FilledTonalToggleButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.zxilly.freeclipfinder.R
import dev.zxilly.freeclipfinder.model.UiState
import dev.zxilly.freeclipfinder.ui.theme.LoadingShapes
import dev.zxilly.freeclipfinder.ui.theme.LocalReducedMotion

@Composable
internal fun FinderIcon(@DrawableRes id: Int, label: String? = null, modifier: Modifier = Modifier, tint: Color = Color.Unspecified) {
    if (tint == Color.Unspecified) {
        Icon(painterResource(id), label, modifier)
    } else {
        Icon(painterResource(id), label, modifier, tint)
    }
}

@Composable
internal fun FinderLoading(label: String, size: Dp = 24.dp, contained: Boolean = false, color: Color = MaterialTheme.colorScheme.primary) {
    if (LocalReducedMotion.current) {
        Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    } else if (contained) {
        ContainedLoadingIndicator(Modifier.size(size), indicatorColor = color, polygons = LoadingShapes)
    } else {
        LoadingIndicator(Modifier.size(size), color = color, polygons = LoadingShapes)
    }
}

@Composable
internal fun FinderButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tonal: Boolean = false,
    busyLabel: String? = null,
    @DrawableRes icon: Int? = null,
    height: Dp = 56.dp
) {
    val shape = ButtonDefaults.shapes(shape = CircleShape, pressedShape = RoundedCornerShape(if (height < 48.dp) 8.dp else 16.dp))
    val sizing = modifier.minimumInteractiveComponentSize().heightIn(min = height)
    val content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        if (busyLabel != null) {
            FinderLoading(busyLabel, color = MaterialTheme.colorScheme.onPrimary)
        } else {
            icon?.let {
                FinderIcon(it, modifier = Modifier.size(if (height < 48.dp) 18.dp else 20.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(label, style = MaterialTheme.typography.labelLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (tonal) {
        FilledTonalButton(onClick, shape, sizing, enabled = enabled && busyLabel == null, content = content)
    } else {
        val colors = MaterialTheme.colorScheme
        val buttonColors = if (busyLabel == null) {
            ButtonDefaults.buttonColors()
        } else {
            ButtonDefaults.buttonColors(
                disabledContainerColor = colors.primary,
                disabledContentColor = colors.onPrimary
            )
        }
        Button(onClick, shape, sizing, enabled = enabled && busyLabel == null, colors = buttonColors, content = content)
    }
}

@Composable
internal fun StatusPill(label: String, background: Color, foreground: Color, modifier: Modifier = Modifier) {
    Box(modifier.background(background, CircleShape).heightIn(min = 24.dp).padding(horizontal = 8.dp, vertical = 3.dp), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.labelMediumEmphasized, color = foreground)
    }
}

@Composable
internal fun FinderFeedback(state: UiState<*>, done: Int? = null, showLoading: Boolean = true) {
    val error = (state as? UiState.Error)?.error
    if (error != null) {
        ErrorBanner(errorText(error.code, error.problem.name, error.detail))
    } else if (showLoading || state !is UiState.Loading) {
        StatusFeedback(state is UiState.Loading, null, done.takeIf { state is UiState.Data })
    }
}

@Composable
internal fun ErrorBanner(message: String, urgent: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(colors.errorContainer, MaterialTheme.shapes.medium).padding(12.dp)
            .semantics { liveRegion = if (urgent) LiveRegionMode.Assertive else LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FinderIcon(R.drawable.finder_error, tint = colors.onErrorContainer)
        Text(message, color = colors.onErrorContainer, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun <T> FinderChoices(options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val vertical = LocalDensity.current.fontScale >= 1.5f
    val content: @Composable (T, Int, Modifier) -> Unit = { option, index, modifier ->
        val connected = when {
            vertical -> FilledTonalToggleButtonDefaults.shapesFor(FilledTonalToggleButtonDefaults.size)
            index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes(checkedShape = CircleShape)
            index == options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes(checkedShape = CircleShape)
            else -> ButtonGroupDefaults.connectedMiddleButtonShapes(checkedShape = CircleShape)
        }
        FilledTonalToggleButton(
            checked = option == selected,
            onCheckedChange = { onSelect(option) },
            modifier = modifier.heightIn(min = 48.dp),
            shapes = connected,
            contentPadding = PaddingValues(horizontal = 8.dp),
            colors = FilledTonalToggleButtonDefaults.colors(
                checkedContainerColor = scheme.primaryContainer,
                checkedContentColor = scheme.onPrimaryContainer
            )
        ) { Text(label(option), style = MaterialTheme.typography.labelLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    if (vertical) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEachIndexed { index, option -> content(option, index, Modifier.fillMaxWidth()) }
        }
    } else {
        Row(
            Modifier.fillMaxWidth().border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.large).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) { options.forEachIndexed { index, option -> content(option, index, Modifier.weight(1f)) } }
    }
}
