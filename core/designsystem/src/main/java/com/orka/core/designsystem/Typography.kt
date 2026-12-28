package com.orka.core.designsystem

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

val Satoshi = FontFamily(
    Font(R.font.satoshi_regular, FontWeight.Normal),
    Font(R.font.satoshi_medium, FontWeight.Medium),
    Font(R.font.satoshi_bold, FontWeight.Bold),
)

private fun satoshi(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, tracking: Double = 0.0) = TextStyle(
    fontFamily = Satoshi,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.em,
    // Fixed-width figures, so a countdown doesn't shuffle sideways as it ticks.
    fontFeatureSettings = "tnum",
)

/** One family. Hierarchy comes from size and weight; the display sizes belong to time. */
val OrkaTypography = Typography(
    displayLarge = satoshi(72, 74, FontWeight.Bold, -0.045),
    displayMedium = satoshi(44, 48, FontWeight.Bold, -0.035),
    displaySmall = satoshi(34, 40, FontWeight.Bold, -0.03),
    headlineLarge = satoshi(28, 34, FontWeight.Bold, -0.02),
    headlineMedium = satoshi(22, 28, FontWeight.Medium, -0.015),
    headlineSmall = satoshi(19, 25, FontWeight.Medium, -0.01),
    titleLarge = satoshi(24, 28, FontWeight.Bold, -0.02),
    titleMedium = satoshi(17, 23, FontWeight.Medium),
    titleSmall = satoshi(15, 20, FontWeight.Medium),
    bodyLarge = satoshi(16, 23),
    bodyMedium = satoshi(15, 21),
    bodySmall = satoshi(13, 18),
    labelLarge = satoshi(17, 22, FontWeight.Bold),
    labelMedium = satoshi(14, 18, FontWeight.Medium),
    labelSmall = satoshi(12, 16, FontWeight.Medium),
)
