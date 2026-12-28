package com.orka.core.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.orka.core.model.ActionEmphasis

// Every container role is set: any left out falls back to Material's lavender-tinted defaults.
private val OrkaColors = darkColorScheme(
    primary = OrkaUltra,
    onPrimary = OrkaIce,
    primaryContainer = OrkaUltraDeep,
    onPrimaryContainer = OrkaIce,
    secondary = OrkaGlacier,
    onSecondary = OrkaAbyss,
    secondaryContainer = OrkaRidge,
    onSecondaryContainer = OrkaIce,
    tertiary = OrkaGlint,
    onTertiary = OrkaAbyss,
    background = OrkaAbyss,
    onBackground = OrkaIce,
    surface = OrkaAbyss,
    onSurface = OrkaIce,
    surfaceVariant = OrkaShelf,
    onSurfaceVariant = OrkaMist,
    surfaceTint = OrkaUltra,
    surfaceContainerLowest = OrkaAbyss,
    surfaceContainerLow = OrkaTrench,
    surfaceContainer = OrkaTrench,
    surfaceContainerHigh = OrkaShelf,
    surfaceContainerHighest = OrkaShelf,
    outline = OrkaMist,
    outlineVariant = OrkaRidge,
    error = OrkaFlare,
    onError = OrkaAbyss,
    scrim = OrkaAbyss,
)

object OrkaSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 16.dp
    val lg = 24.dp
    val xl = 40.dp

    /** Side margin shared by every screen. */
    val edge = 24.dp
}

/** ORKA is dark only: the blue reads as light in the dark, which is the whole idea. */
@Composable
fun OrkaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = OrkaColors, typography = OrkaTypography, content = content)
}

@Composable
fun OrkaSurface(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        content = content,
    )
}

@Composable
fun OrkaScreenContainer(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(horizontal = OrkaSpacing.edge, vertical = OrkaSpacing.lg),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(OrkaSpacing.md),
        content = content,
    )
}

/** Screen title with an optional line of context under it. */
@Composable
fun OrkaScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    Column(modifier.padding(bottom = OrkaSpacing.sm), verticalArrangement = Arrangement.spacedBy(OrkaSpacing.xs)) {
        Text(title, style = MaterialTheme.typography.displaySmall)
        supporting?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = OrkaMist) }
    }
}

@Composable
fun OrkaActionButton(
    text: String,
    emphasis: ActionEmphasis,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    // On a blue field the usual blue button would vanish, so the scheme inverts.
    onWater: Boolean = false,
    onClick: () -> Unit,
) {
    val (container, label) = when (emphasis) {
        ActionEmphasis.PRIMARY -> if (onWater) OrkaIce to OrkaUltraDeep else OrkaUltra to OrkaIce
        ActionEmphasis.SECONDARY -> if (onWater) OrkaAbyss.copy(alpha = 0.38f) to OrkaIce else OrkaShelf to OrkaIce
        ActionEmphasis.TERTIARY -> Color.Transparent to if (onWater) OrkaIce else OrkaMist
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.965f else 1f, spring(dampingRatio = 0.5f, stiffness = 700f), label = "press")
    val containerColor by animateColorAsState(if (enabled) container else container.copy(alpha = container.alpha * 0.45f), label = "container")
    val haptics = LocalHapticFeedback.current

    Button(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .heightIn(min = if (emphasis == ActionEmphasis.PRIMARY) 60.dp else 52.dp),
        onClick = {
            haptics.performHapticFeedback(
                if (emphasis == ActionEmphasis.PRIMARY) HapticFeedbackType.Confirm else HapticFeedbackType.ContextClick,
            )
            onClick()
        },
        enabled = enabled,
        interactionSource = interaction,
        shape = RoundedCornerShape(if (emphasis == ActionEmphasis.PRIMARY) 20.dp else 16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = label,
            disabledContainerColor = containerColor,
            disabledContentColor = label.copy(alpha = 0.5f),
        ),
    ) {
        Text(
            text = text,
            textAlign = TextAlign.Center,
            style = if (emphasis == ActionEmphasis.PRIMARY) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleSmall,
        )
    }
}

/** Two equally weighted secondary actions side by side. */
@Composable
fun OrkaButtonPair(modifier: Modifier = Modifier, first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(OrkaSpacing.sm)) {
        first(Modifier.weight(1f))
        second(Modifier.weight(1f))
    }
}

/** Text placed directly on a drawn background has no Surface to take its colour from. */
@Composable
fun OnWater(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides OrkaIce, content = content)
}
