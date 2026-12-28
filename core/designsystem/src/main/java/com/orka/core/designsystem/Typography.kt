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

private fun display(size: Int, line: Int) = TextStyle(
    fontFamily = BricolageDisplay,
    fontWeight = FontWeight.ExtraBold,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = (-0.035).em,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

/** The display sizes belong to time and to what the user typed. */
val OrkaTypography = Typography(
    displayLarge = display(84, 80),
    displayMedium = display(56, 56),
    displaySmall = display(40, 43),
    headlineLarge = display(32, 36),
    headlineMedium = text(23, 28, FontWeight.Bold, -0.015),
    headlineSmall = text(20, 25, FontWeight.Bold, -0.01),
    titleLarge = text(23, 28, FontWeight.Bold, -0.015),
    titleMedium = text(17, 23, FontWeight.Bold),
    titleSmall = text(15, 20, FontWeight.Bold),
    bodyLarge = text(17, 24),
    bodyMedium = text(15, 21),
    bodySmall = text(14, 19),
    labelLarge = text(20, 24, FontWeight.Bold),
    labelMedium = text(15, 19),
    labelSmall = text(13, 17),
)
