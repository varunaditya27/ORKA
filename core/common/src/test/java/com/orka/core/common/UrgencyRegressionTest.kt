package com.orka.core.common

import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import org.junit.Test

class UrgencyRegressionTest {
    private val now = Instant.parse("2026-03-30T09:00:00Z")
    private fun score(d: Duration, effort: Int) = UrgencyCalculator.urgencyScore(now.plus(d), now, effort)

    @Test
    fun bigTaskNextMonthNeverOutranksSmallTaskDueSoon() {
        assertThat(score(Duration.ofDays(30), 180)).isLessThan(score(Duration.ofDays(2), 30))
        assertThat(score(Duration.ofDays(2), 180)).isLessThan(score(Duration.ofHours(5), 15))
    }

    @Test
    fun overdueIsTheCeiling() {
        assertThat(score(Duration.ofHours(-1), 15)).isEqualTo(5f)
        assertThat(score(Duration.ofHours(5), 15)).isLessThan(5f)
    }

    @Test
    fun effortBreaksTiesWithinATier() {
        assertThat(score(Duration.ofHours(5), 120)).isGreaterThan(score(Duration.ofHours(5), 15))
    }
}
