package com.orka.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import org.junit.Test

class TimeLightTest {
    private fun contrast(a: Color, b: Color): Float {
        val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
        return (light + 0.05f) / (dark + 0.05f)
    }

    @Test
    fun textIsReadableHoweverCloseTheDeadline() {
        for (hours in listOf(-500L, -1L) + (0L..900L)) {
            val glow = TimeLight.at(Duration.ofHours(hours))
            for (ground in listOf(glow.body, glow.far)) {
                assertWithMessage("text at $hours h").that(contrast(OrkaFoam, ground)).isAtLeast(4.5f)
            }
            // Quiet text is only used on tasks more than 36 hours away.
            if (hours > 36) assertWithMessage("quiet text at $hours h").that(contrast(OrkaMist, glow.far)).isAtLeast(4.5f)
        }
    }

    @Test
    fun onlyLateTasksAreWarm() {
        assertThat(TimeLight.at(Duration.ofMinutes(-1))).isEqualTo(TimeLight.Late)
        for (hours in 0L..900L) {
            val edge = TimeLight.at(Duration.ofHours(hours)).edge
            assertWithMessage("$hours h").that(edge.blue).isAtLeast(edge.red)
        }
    }

    @Test
    fun coloursChangeWithoutJumps() {
        for (hours in 1L..900L) {
            val before = TimeLight.at(Duration.ofHours(hours - 1)).edge
            val after = TimeLight.at(Duration.ofHours(hours)).edge
            val step = maxOf(kotlin.math.abs(before.red - after.red), kotlin.math.abs(before.green - after.green), kotlin.math.abs(before.blue - after.blue))
            assertWithMessage("step at $hours h").that(step).isLessThan(0.05f)
        }
    }

    @Test
    fun lightOnlyGrowsAsTimeRunsOut() {
        var before = 0f
        for (hours in 900L downTo 0L) {
            val fill = TimeLight.fill(Duration.ofHours(hours))
            assertWithMessage("$hours h").that(fill).isAtLeast(before)
            before = fill
        }
        assertThat(before).isEqualTo(1f)
        assertThat(TimeLight.fill(Duration.ofHours(-4))).isEqualTo(1f)
        // A day out is about halfway; a task far off still shows a little.
        assertThat(TimeLight.fill(Duration.ofHours(24))).isWithin(0.06f).of(0.55f)
        assertThat(TimeLight.fill(Duration.ofDays(400))).isGreaterThan(0f)
    }

    @Test
    fun daysAreNamedTheWayPeopleSayThem() {
        val zone = ZoneId.systemDefault()
        val now = Instant.parse("2026-12-28T06:00:00Z")
        fun inDays(days: Long) = dayWord(now.atZone(zone).plusDays(days).toInstant(), now)
        assertThat(inDays(0)).isEqualTo("today")
        assertThat(inDays(1)).isEqualTo("tomorrow")
        assertThat(inDays(3)).isEqualTo("Thursday")
        assertThat(inDays(12)).isEqualTo("9 Jan")
    }
}
