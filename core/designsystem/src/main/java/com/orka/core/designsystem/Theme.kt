package com.orka.core.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.orka.core.model.ActionEmphasis

// Every container role is set: any left out falls back to Material's lavender-tinted defaults.
private val OrkaColors = darkColorScheme(
    primary = OrkaElectric,
    onPrimary = OrkaFoam,
    primaryContainer = OrkaElectric,
    onPrimaryContainer = OrkaFoam,
    secondary = OrkaCyan,
    onSecondary = OrkaInk,
    secondaryContainer = OrkaElectric,
    onSecondaryContainer = OrkaFoam,
    tertiary = OrkaCyan,
    onTertiary = OrkaInk,
    background = OrkaAbyss,
    onBackground = OrkaFoam,
    surface = OrkaAbyss,
    onSurface = OrkaFoam,
    surfaceVariant = OrkaGraphite,
    onSurfaceVariant = OrkaMist,
    surfaceTint = OrkaElectric,
    surfaceContainerLowest = OrkaAbyss,
    surfaceContainerLow = OrkaGraphite,
    surfaceContainer = OrkaGraphite,
    surfaceContainerHigh = OrkaGraphite,
    surfaceContainerHighest = OrkaGraphite,
    outline = OrkaMist,
    outlineVariant = OrkaGraphite,
    error = OrkaEmber,
    onError = OrkaInk,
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

/** ORKA is dark only: silver and light need the black around them. */
@Composable
fun OrkaTheme(content: @Composable () -> Unit) {
    val width = LocalConfiguration.current.screenWidthDp
    val typography = remember(width) { orkaTypography((width / 380f).coerceIn(0.84f, 1f)) }
    MaterialTheme(colorScheme = OrkaColors, typography = typography, content = content)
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

/** Room for the bar that floats over the bottom of the main screens. */
@Composable
fun BarSpace(modifier: Modifier = Modifier) {
    Spacer(modifier.navigationBarsPadding().height(100.dp))
}

/** Silver for the main action, smoked glass for the others, bare text for the way out. */
@Composable
fun OrkaActionButton(
    text: String,
    emphasis: ActionEmphasis,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.975f else 1f, spring(stiffness = 900f), label = "press")
    val strength by animateFloatAsState(if (enabled) 1f else 0.4f, label = "enabled")
    val haptics = LocalHapticFeedback.current
    val height = when (emphasis) {
        ActionEmphasis.PRIMARY -> 60.dp
        ActionEmphasis.SECONDARY -> 52.dp
        ActionEmphasis.TERTIARY -> 48.dp
    }
    val shape = if (emphasis == ActionEmphasis.PRIMARY) TailShape else RoundedCornerShape(26.dp)
    Box(
        modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .heightIn(min = height)
            .clip(shape)
            .then(
                when (emphasis) {
                    ActionEmphasis.PRIMARY -> Modifier.background(Silver, shape, strength)
                    ActionEmphasis.SECONDARY -> Modifier.glass(shape, strength)
                    ActionEmphasis.TERTIARY -> Modifier
                },
            )
            .clickable(interaction, ripple(color = if (emphasis == ActionEmphasis.PRIMARY) OrkaInk else OrkaFoam), enabled, role = Role.Button) {
                haptics.performHapticFeedback(
                    if (emphasis == ActionEmphasis.PRIMARY) HapticFeedbackType.Confirm else HapticFeedbackType.ContextClick,
                )
                onClick()
            }
            .padding(horizontal = OrkaSpacing.md, vertical = OrkaSpacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            textAlign = TextAlign.Center,
            color = (if (emphasis == ActionEmphasis.PRIMARY) OrkaInk else OrkaFoam).copy(alpha = if (enabled) 1f else 0.6f),
            style = if (emphasis == ActionEmphasis.PRIMARY) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium,
        )
    }
}

/** A drop with its tail at the bottom left, echoing the logo. Marks the main action. */
val TailShape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp, bottomEnd = 30.dp, bottomStart = 9.dp)

/** Smoked glass, with light along the upper edge. */
fun Modifier.glass(shape: Shape, strength: Float = 1f) = this
    .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.17f * strength), Color.White.copy(alpha = 0.05f * strength))), shape)
    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.38f * strength), Color.White.copy(alpha = 0.04f))), shape)

/** Two equally weighted secondary actions side by side. */
@Composable
fun OrkaButtonPair(modifier: Modifier = Modifier, first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    // Equally tall too, when large text wraps in only one of them.
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        first(Modifier.weight(1f).fillMaxHeight())
        second(Modifier.weight(1f).fillMaxHeight())
    }
}

/** Content that goes on below the edge of [scroll] fades out there instead of being cut through. */
fun Modifier.fadingEnd(scroll: ScrollState): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        if (scroll.canScrollForward) {
            drawRect(
                Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - 36.dp.toPx(), endY = size.height),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/** Text placed directly on drawn light has no Surface to take its colour from. */
@Composable
fun OnLight(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides OrkaFoam, content = content)
}
