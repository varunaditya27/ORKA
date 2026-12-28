package com.orka.core.designsystem

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

// One typeface in two cuts: the text cut is open and sturdy, the display cut tight and sharp.
private val Bricolage = FontFamily(
    Font(R.font.bricolage_medium, FontWeight.Medium),
    Font(R.font.bricolage_bold, FontWeight.Bold),
)
private val BricolageDisplay = FontFamily(Font(R.font.bricolage_display, FontWeight.ExtraBold))

private fun text(size: Int, line: Int, weight: FontWeight = FontWeight.Medium, tracking: Double = 0.0) =
    TextStyle(fontFamily = Bricolage, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = tracking.em)

private fun display(size: Int, line: Int, scale: Float) = TextStyle(
    fontFamily = BricolageDisplay,
    fontWeight = FontWeight.ExtraBold,
    fontSize = (size * scale).sp,
    lineHeight = (line * scale).sp,
    letterSpacing = (-0.035).em,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

/**
 * The display sizes belong to time and to what the user typed. They give way on narrow phones:
 * [scale] is 1 from 380 dp up; text sizes stay as they are, since those are already as small as they
 * should get.
 */
fun orkaTypography(scale: Float) = Typography(
    displayLarge = display(64, 62, scale),
    displayMedium = display(42, 44, scale),
    displaySmall = display(32, 36, scale),
    headlineLarge = display(26, 30, scale),
    headlineMedium = text(20, 25, FontWeight.Bold, -0.015),
    headlineSmall = text(18, 23, FontWeight.Bold, -0.01),
    titleLarge = text(20, 25, FontWeight.Bold, -0.015),
    titleMedium = text(16, 21, FontWeight.Bold),
    titleSmall = text(14, 19, FontWeight.Bold),
    bodyLarge = text(16, 22),
    bodyMedium = text(14, 19),
    bodySmall = text(13, 17),
    labelLarge = text(18, 22, FontWeight.Bold),
    labelMedium = text(14, 18),
    labelSmall = text(12, 16),
)
