package com.orka.core.designsystem

import androidx.compose.ui.graphics.Color
import com.orka.core.common.UrgencyTier

// One hue family (OKLCH hue ~270), from blue-black up to ice. Depth is lightness, never a shadow.
val OrkaAbyss = Color(0xFF03040B)
val OrkaTrench = Color(0xFF0A0E1E)
val OrkaShelf = Color(0xFF141B36)
val OrkaRidge = Color(0xFF26305A)

/** The brand blue. Covers areas, not just accents: it is the colour of time pressing. */
val OrkaUltra = Color(0xFF2A3DF5)
val OrkaUltraDeep = Color(0xFF1A2494)

val OrkaIce = Color(0xFFEEF1FF)
val OrkaGlacier = Color(0xFF93A8FF)
val OrkaMist = Color(0xFFA3ADCF)

/** The glint in the logo's swell. Only for "look here": focus, a guess to check, a live state. */
val OrkaGlint = Color(0xFF4FE3F5)

/** The only warm colour in the app, so that it can mean exactly one thing: too late, or failed. */
val OrkaFlare = Color(0xFFFF7A59)

/** Light fades with depth: the further off a deadline is, the dimmer its time reads. */
fun urgencyColor(tier: UrgencyTier, isOverdue: Boolean = false): Color = when {
    isOverdue -> OrkaFlare
    tier == UrgencyTier.CRITICAL -> OrkaIce
    tier == UrgencyTier.URGENT -> OrkaGlacier
    else -> OrkaMist
}
