package com.orka.data.scheduler

import com.google.common.truth.Truth.assertThat
import com.orka.core.model.BehaviorProfile
import com.orka.core.model.PreEventProfile
import com.orka.core.model.PrimitiveType
import com.orka.core.model.ReminderEvent
import com.orka.core.model.SchedulingContext
import com.orka.core.testing.TestFixtures
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Test

class SchedulerRegressionTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val now: ZonedDateTime = ZonedDateTime.of(2026, 3, 30, 10, 0, 0, 0, ist)

    private fun ctx(at: ZonedDateTime = now, profile: BehaviorProfile = BehaviorProfile()) =
        SchedulingContext(profile = profile, interactionHistory = emptyList(), now = at.toInstant())

    private fun rule(deadline: ZonedDateTime, at: ZonedDateTime = now, effort: Int = 45): List<ReminderEvent> = runBlocking {
        RuleBasedSchedulerPolicy().schedule(
            TestFixtures.task(deadline = deadline.toInstant(), estimatedEffortMinutes = effort),
            ctx(at),
        )
    }

    private fun event(start: ZonedDateTime, profile: PreEventProfile, title: String = "Sync", at: ZonedDateTime = now) =
        PreEventSchedulerPolicy().schedule(
            TestFixtures.task(
                title = title,
                deadline = start.toInstant(),
                primitiveType = PrimitiveType.EVENT,
                eventStartTime = start.toInstant(),
                preEventProfile = profile,
            ),
            ctx(at),
        )

    @Test
    fun remindersWhoseMomentHasPassedAreDroppedNotFiredRightAfterCapture() {
        // Due in 10h: the 12h-before reminder is already gone, so nothing should ring within minutes.
        val first = rule(now.plusHours(10)).first()
        assertThat(Duration.between(now.toInstant(), first.scheduledTime)).isAtLeast(Duration.ofMinutes(30))
    }

    @Test
    fun shortDeadlineStillGetsAReminderCloseToIt() {
        val deadline = now.plusMinutes(45)
        val last = rule(deadline).last()
        assertThat(Duration.between(last.scheduledTime, deadline.toInstant())).isAtMost(Duration.ofMinutes(15))
    }

    @Test
    fun longLeadTasksAreRemindedOnTheFinalDay() {
        val deadline = now.plusDays(10).withHour(18)
        val last = rule(deadline).last()
        assertThat(Duration.between(last.scheduledTime, deadline.toInstant())).isAtMost(Duration.ofHours(3))
    }

    @Test
    fun effortMovesTheLastSensibleStartEarlier() {
        val deadline = now.plusDays(2).withHour(18)
        val small = rule(deadline, effort = 30).map { it.scheduledTime }
        val large = rule(deadline, effort = 180).map { it.scheduledTime }
        assertThat(large).isNotEqualTo(small)
    }

    @Test
    fun ruleBasedRemindersAvoidTheMiddleOfTheNight() {
        // Due 9 AM: the 8h and 4h offsets land at 1 AM and 5 AM.
        val reminders = rule(now.plusDays(1).withHour(9))
        val hours = reminders.map { it.scheduledTime.atZone(ist).hour }
        assertThat(hours.filter { it >= 23 || it < 7 }).isEmpty()
        assertThat(reminders).isNotEmpty()
    }

    @Test
    fun overdueTaskGetsNoPreDeadlineReminder() {
        assertThat(rule(now.minusHours(2))).isEmpty()
    }

    @Test
    fun imminentEventLabelsTellTheTruth() {
        val labels = event(now.plusMinutes(90), PreEventProfile.MEETING).associate { it.minutesBeforeAnchor to it.reminderLabel }
        // 45 minutes out is not "starting now".
        assertThat(labels[45L]).doesNotContain("starting now")
        assertThat(labels[45L]).contains("45")
        assertThat(event(now.plusMinutes(80), PreEventProfile.EXAM).first { it.minutesBeforeAnchor == 40L }.reminderLabel)
            .doesNotContain("15 minutes")
    }

    @Test
    fun reminderShiftedOutOfQuietHoursStatesItsRealLeadTime() {
        // Exam at 9:00 -> the 3h reminder (6:00) moves to 7:30, which is 90 minutes before.
        val exam = now.plusDays(1).withHour(9)
        val moved = event(exam, PreEventProfile.EXAM).first {
            it.scheduledTime == exam.withHour(7).withMinute(30).toInstant()
        }
        assertThat(moved.minutesBeforeAnchor).isEqualTo(90L)
        assertThat(moved.reminderLabel).doesNotContain("3 hours")
    }

    @Test
    fun callLabelDoesNotSayCallTwice() {
        event(now.plusHours(5), PreEventProfile.CALL, title = "Call mom").forEach {
            assertThat(it.reminderLabel).doesNotContain("Call Call")
        }
    }

    @Test
    fun adaptiveDoesNotDropRemindersThatAlignmentPushesPastAnEarlyDeadline() = runBlocking<Unit> {
        // Captured 8 PM, due 8 AM. Aligning forward to 9 AM would pass the deadline.
        val at = now.withHour(20)
        val reminders = AdaptiveSchedulerPolicy().schedule(
            TestFixtures.task(deadline = at.plusHours(12).toInstant()),
            ctx(at, BehaviorProfile(productiveStartHour = 9, productiveEndHour = 21, snoozeRate = 0.1f)),
        )
        assertThat(reminders.map { it.scheduledTime.atZone(ist).hour }).contains(21)
    }

    /** One reminder moved to 10:30 PM exactly used to join another planned for 10:30 PM and 20 seconds. */
    @Test
    fun movingRemindersOutOfTheNightNeverMakesTwoRingTogether() = runBlocking {
        val midnight = Instant.parse("2026-12-28T18:30:20Z")
        repeat(24 * 12) { slot ->
            val now = midnight.plus(Duration.ofMinutes(slot * 5L))
            listOf(30, 90, 120, 180).forEach { effort ->
                val task = TestFixtures.task(deadline = now.plus(Duration.ofDays(2)), estimatedEffortMinutes = effort)
                val times = RuleBasedSchedulerPolicy()
                    .schedule(task, SchedulingContext(TestFixtures.behaviorProfile(), emptyList(), now)).map { it.scheduledTime }
                times.zipWithNext { a, b -> assertThat(Duration.between(a, b)).isAtLeast(Duration.ofMinutes(3)) }
            }
        }
    }
}
