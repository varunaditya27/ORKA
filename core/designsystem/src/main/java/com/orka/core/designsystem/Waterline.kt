package com.orka.core.designsystem

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant
import kotlin.math.PI
import kotlin.math.sin

/** How much of the time between capture and deadline is gone: 0 just captured, 1 due or overdue. */
fun timeSpentFraction(createdAt: Instant, deadline: Instant, now: Instant): Float {
    val total = Duration.between(createdAt, deadline).seconds
    if (total <= 0) return 1f
    return (Duration.between(createdAt, now).seconds.toFloat() / total).coerceIn(0f, 1f)
}

/** The logo's swell: a long back and a steeper face, unlike a plain sine. */
private fun swell(x: Float, phase: Float): Float {
    val t = x * 2f * PI.toFloat() + phase
    return sin(t + 0.55f * sin(t))
}

/**
 * ORKA's signature. Blue rises from the bottom edge as time runs out; [level] is the share of the
 * height it fills. It settles to a new level like water does, and only keeps moving while [flowing],
 * which is reserved for something happening right now: an alarm ringing, the model thinking.
 */
@Composable
fun Waterline(
    level: Float,
    modifier: Modifier = Modifier,
    flowing: Boolean = false,
    calm: Boolean = false,
) {
    var shown by rememberSaveable { mutableFloatStateOf(0f) }
    LaunchedEffect(level) { shown = level.coerceIn(0f, 1f) }
    val height by animateFloatAsState(
        targetValue = shown,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessVeryLow),
        label = "water level",
    )
    val phase = if (flowing) rememberFlow() else remember { mutableFloatStateOf(0.9f) }

    Canvas(modifier.fillMaxSize()) {
        if (height <= 0.001f) return@Canvas
        val amplitude = minOf(26.dp.toPx(), size.height * 0.06f)
        val line = size.height * (1f - height)
        // Read here, in the draw phase, so a moving surface redraws without recomposing anything.
        val shift = phase.value
        drawPath(
            surface(line - amplitude * 0.9f, amplitude, -shift * 0.7f + 2.1f),
            color = if (calm) OrkaShelf else OrkaUltraDeep,
        )
        val front = surface(line, amplitude, shift)
        drawPath(
            front,
            Brush.verticalGradient(
                if (calm) listOf(OrkaUltraDeep, OrkaTrench) else listOf(OrkaUltra, OrkaUltraDeep),
                startY = line,
                endY = size.height + amplitude,
            ),
        )
    }
}

@Composable
private fun rememberFlow(): State<Float> = rememberInfiniteTransition(label = "flow").animateFloat(
    initialValue = 0f,
    // The two layers run at 1 and 0.7 of this; ten turns bring both back to where they started.
    targetValue = 20f * PI.toFloat(),
    animationSpec = infiniteRepeatable(tween(70_000, easing = LinearEasing), RepeatMode.Restart),
    label = "phase",
)

private fun androidx.compose.ui.graphics.drawscope.DrawScope.surface(line: Float, amplitude: Float, phase: Float) = Path().apply {
    val steps = 48
    moveTo(0f, line + amplitude * swell(0f, phase))
    for (i in 1..steps) {
        val x = i / steps.toFloat()
        lineTo(size.width * x, line + amplitude * swell(x * 0.8f, phase))
    }
    lineTo(size.width, size.height)
    lineTo(0f, size.height)
    close()
}

/** A block of blue whose lower edge is the same swell; used where pressing time sits at the top. */
object SwellShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val depth = with(density) { 14.dp.toPx() }
        return Outline.Generic(
            Path().apply {
                moveTo(0f, 0f)
                lineTo(size.width, 0f)
                val steps = 48
                for (i in steps downTo 0) {
                    val x = i / steps.toFloat()
                    lineTo(size.width * x, size.height - depth + depth * swell(x * 0.8f, 0.9f))
                }
                close()
            },
        )
    }
}
