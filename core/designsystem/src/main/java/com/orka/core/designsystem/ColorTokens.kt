package com.orka.core.designsystem

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// The logo's three materials: black, a silver fin, and an electric blue wave.

/** The ground of every screen. Black with a breath of blue, as behind the logo. */
val OrkaAbyss = Color(0xFF030711)
val OrkaGraphite = Color(0xFF12151F)

/** Text on silver. */
val OrkaInk = Color(0xFF070A12)

val OrkaFoam = Color(0xFFF3F6FB)

/** Quieter text: the shaded side of the fin. */
val OrkaMist = Color(0xFFAAB3C5)

val OrkaElectric = Color(0xFF0A5CF5)
val OrkaCyan = Color(0xFF3CC8F5)

/** Only for what is late or has failed. */
val OrkaEmber = Color(0xFFFF8A5C)

/** Polished metal, lit from above like the wordmark. For numbers and headings. */
val SilverText = Brush.verticalGradient(0f to Color.White, 0.45f to Color(0xFFEDF0F6), 1f to Color(0xFFB4BCCB))

val Silver = Brush.linearGradient(
    0f to Color.White,
    0.5f to Color(0xFFE3E8EF),
    1f to Color(0xFFB7C0CF),
    start = Offset.Zero,
    end = Offset(520f, 620f),
)

/** The wave under the logo's fin. */
val ElectricWave = Brush.linearGradient(listOf(Color(0xFF0B49E8), Color(0xFF1492F5), Color(0xFF7DEBFA)), Offset.Zero, Offset(210f, -60f))
