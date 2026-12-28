package com.orka.core.designsystem

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import java.time.Duration
import kotlin.math.ln

/** Light that starts almost black at [far], gathers into [body] and ends in a bright [edge]. */
@Immutable
data class Glow(val edge: Color, val body: Color, val far: Color)

/**
 * The one visual idea in ORKA: light fills from the left as time runs out, and reaches the right
 * edge at the deadline. Every task uses the same scale, so they can be compared at a glance. Light
 * is used for nothing else; screens that aren't about a deadline are plain black.
 */
object TimeLight {
    val Late = Glow(Color(0xFFFFA05A), Color(0xFF94222A), Color(0xFF24070E))
    private val Now = Glow(Color(0xFFA6FDF8), Color(0xFF06719B), Color(0xFF032338))
    private val Hours = Glow(Color(0xFF5CE0FC), Color(0xFF0868BE), Color(0xFF041C42))
    private val Days = Glow(Color(0xFF3FA2FF), Color(0xFF0D47C4), Color(0xFF05133A))
    private val Week = Glow(Color(0xFF6E86F0), Color(0xFF1B2F86), Color(0xFF070C24))
    private val Weeks = Glow(Color(0xFFA9B4CC), Color(0xFF28304A), Color(0xFF090C16))
    private val Someday = Glow(Color(0xFFB4BCCB), Color(0xFF232732), Color(0xFF080A10))

    private val byHoursLeft = listOf(0f to Now, 12f to Hours, 60f to Days, 150f to Week, 300f to Weeks, 720f to Someday)

    fun at(left: Duration): Glow {
        if (left.isNegative) return Late
        val hours = left.toMinutes() / 60f
        val next = byHoursLeft.indexOfFirst { it.first > hours }
        if (next < 0) return Someday
        val (from, nearer) = byHoursLeft[next - 1]
        val (to, further) = byHoursLeft[next]
        val t = (hours - from) / (to - from)
        return Glow(lerp(nearer.edge, further.edge, t), lerp(nearer.body, further.body, t), lerp(nearer.far, further.far, t))
    }

    /**
     * How far the light has come. Logarithmic, as urgency is: the last day takes up half the width,
     * and a month out there is only a sliver.
     */
    fun fill(left: Duration): Float {
        if (left.isNegative) return 1f
        val hours = left.toMinutes() / 60f
        return (1f - ln(1f + hours) / ln(1f + 24f * 30f) * 0.92f).coerceIn(0.05f, 1f)
    }
}
