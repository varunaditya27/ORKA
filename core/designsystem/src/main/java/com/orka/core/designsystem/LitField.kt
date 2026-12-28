package com.orka.core.designsystem

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.random.Random

/** Draws [glow] across the first [fill] of the width. See [TimeLight] for what that means. */
fun Modifier.litField(fill: Float, glow: Glow): Modifier = litField({ fill }, glow)

/** [fill] is read while drawing, so light that moves redraws without recomposing anything. */
fun Modifier.litField(fill: () -> Float, glow: Glow): Modifier = drawBehind {
    clipRect { drawLight(fill(), glow) }
    drawRect(grain)
}

private fun DrawScope.drawLight(fill: Float, glow: Glow) {
    if (fill <= 0f) return
    // The edge leans forward, like the fin.
    val lean = size.height.coerceAtMost(size.width) * 0.13f
    val full = fill >= 1f
    val x = if (full) size.width + lean + 80.dp.toPx() else size.width * fill
    val end = minOf(x, size.width)

    // Some of it spills into the dark ahead.
    if (!full) {
        val spill = 70.dp.toPx()
        drawPath(
            slab(x - 1f, x + spill, lean),
            Brush.horizontalGradient(0f to glow.edge.copy(alpha = 0.2f), 0.4f to glow.edge.copy(alpha = 0.06f), 1f to Color.Transparent, startX = x, endX = x + spill),
        )
    }
    val lit = slab(-lean, x, lean)
    drawPath(lit, Brush.horizontalGradient(0f to glow.far, 0.55f to lerp(glow.far, glow.body, 0.6f), 1f to glow.body, startX = 0f, endX = end))
    // Gathers low, so the top stays quiet behind the text.
    drawPath(
        lit,
        Brush.radialGradient(
            listOf(glow.edge.copy(alpha = 0.5f), glow.edge.copy(alpha = 0.14f), Color.Transparent),
            center = Offset(end - lean * 0.5f, size.height),
            radius = maxOf(end * 0.6f, size.height * 0.6f),
        ),
    )
    if (full) return
    drawPath(
        slab(x - 2.dp.toPx(), x, lean),
        Brush.verticalGradient(listOf(glow.edge.copy(alpha = 0.35f), glow.edge, lerp(glow.edge, Color.White, 0.6f))),
    )
}

/** From [left] to [right] at mid-height, both sides leaning by [lean]. */
private fun DrawScope.slab(left: Float, right: Float, lean: Float) = Path().apply {
    moveTo(left + lean / 2, 0f)
    lineTo(right + lean / 2, 0f)
    lineTo(right - lean / 2, size.height)
    lineTo(left - lean / 2, size.height)
    close()
}

/** Slow back and forth between [from] and [to]. Only for something happening right now. */
@Composable
fun rememberPulse(from: Float, to: Float, millis: Int): State<Float> = rememberInfiniteTransition(label = "pulse").animateFloat(
    initialValue = from,
    targetValue = to,
    animationSpec = infiniteRepeatable(tween(millis, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    label = "pulse",
)

/** Film grain. Keeps long gradients from banding, and gives the light some texture. */
private val grain: ShaderBrush by lazy {
    val side = 160
    val random = Random(7)
    val pixels = IntArray(side * side) {
        val alpha = random.nextInt(0, 14)
        (alpha shl 24) or if (random.nextBoolean()) 0xFFFFFF else 0x000000
    }
    val image = android.graphics.Bitmap.createBitmap(pixels, side, side, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
    ShaderBrush(ImageShader(image, TileMode.Repeated, TileMode.Repeated))
}
