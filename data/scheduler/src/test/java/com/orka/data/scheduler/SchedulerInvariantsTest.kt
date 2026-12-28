package com.orka.data.scheduler

import com.google.common.truth.Truth.assertWithMessage
import com.orka.core.model.BehaviorProfile
import com.orka.core.model.PreEventProfile
import com.orka.core.model.PrimitiveType
import com.orka.core.model.RlRecommendation
import com.orka.core.model.SchedulingContext
import com.orka.core.testing.FakeAlarmRegistrar
import com.orka.core.testing.FakeRlTrainer
import com.orka.core.testing.FakeSettingsRepository
import com.orka.core.testing.FakeTaskRepository
import com.orka.core.testing.TestFixtures
import java.time.Duration
import java.time.Instant
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** What must hold for every schedule, whatever the policy, task, history or time of day. */
class SchedulerInvariantsTest {
    @Test
    fun everyScheduleIsUsable() = runBlocking {
        val random = Random(7)
        repeat(20_000) {
            val now = Instant.parse("2026-01-01T00:00:00Z").plusSeconds(random.nextLong(365L * 86_400))
            // Log-uniform from 2 minutes to about 60 days, so short deadlines get as much attention as long ones.
            val lead = Duration.ofSeconds((120 * Math.pow(43_200.0, random.nextDouble())).toLong())
            val deadline = now.plus(lead)
            val type = PrimitiveType.entries.random(random)
            val task = TestFixtures.task(
                deadline = deadline,
                primitiveType = type,
                eventStartTime = deadline.takeIf { type != PrimitiveType.TASK },
                preEventProfile = PreEventProfile.entries.random(random).takeIf { type != PrimitiveType.TASK },
                estimatedEffortMinutes = random.nextInt(1, 600),
            )
            val profile = BehaviorProfile(
                productiveStartHour = random.nextInt(24),
                productiveEndHour = random.nextInt(24),
                snoozeRate = random.nextFloat(),
                totalInteractions = random.nextInt(0, 30),
            )
            val repository = FakeTaskRepository()
            val orchestrator = SchedulerOrchestrator(
                RuleBasedSchedulerPolicy(), AdaptiveSchedulerPolicy(), PreEventSchedulerPolicy(), FakeAlarmRegistrar(),
                repository, FakeSettingsRepository(),
                FakeRlTrainer(
                    nextRecommendation = RlRecommendation(listOf(1, 2, 4, 6, 12, 24, 48, 72).random(random), 0.5f).takeIf { random.nextBoolean() },
                ),
            )

            val (mode, reminders) = orchestrator.schedule(task, SchedulingContext(profile, emptyList(), now))

            val what = "$mode $type, now=$now, due in $lead, effort=${task.estimatedEffortMinutes}, window=${profile.productiveStartHour}-${profile.productiveEndHour}"
            val times = reminders.map { it.scheduledTime }
            assertWithMessage("$what: at least one").that(times).isNotEmpty()
            assertWithMessage("$what: sorted").that(times).isInOrder()
            assertWithMessage("$what: in the future").that(times.first()).isGreaterThan(now)
            assertWithMessage("$what: not after the deadline").that(times.last()).isAtMost(deadline)
            assertWithMessage("$what: a bounded number").that(times.size).isAtMost(12)
            assertWithMessage("$what: distinct alarms").that(reminders.map { it.alarmManagerId }).containsNoDuplicates()
            times.zipWithNext { a, b -> assertWithMessage("$what: apart").that(Duration.between(a, b)).isAtLeast(Duration.ofMinutes(3)) }
            reminders.forEach {
                assertWithMessage("$what: stated lead time").that(it.minutesBeforeAnchor)
                    .isEqualTo(Duration.between(it.scheduledTime, deadline).toMinutes())
            }
        }
    }

    @Test
    fun reschedulingAlwaysLandsAtLeastAnHourAhead() {
        val random = Random(11)
        val now = Instant.parse("2026-03-30T04:30:00Z")
        repeat(5_000) {
            val task = TestFixtures.task(deadline = now.plusSeconds(random.nextLong(-90L * 86_400, 30L * 86_400)))
            val moved = defaultRescheduleDeadline(task, now)
            assertWithMessage("from ${task.deadline}").that(moved).isGreaterThan(now.plus(Duration.ofHours(1)))
            assertWithMessage("from ${task.deadline}").that(moved).isGreaterThan(task.deadline)
            assertWithMessage("same time of day").that(Duration.between(task.deadline, moved).seconds % 86_400).isEqualTo(0)
        }
    }
}
