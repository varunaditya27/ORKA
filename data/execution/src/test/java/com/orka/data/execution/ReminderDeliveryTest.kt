package com.orka.data.execution

import com.google.common.truth.Truth.assertThat
import com.orka.core.model.InteractionType
import com.orka.core.model.ReminderStatus
import com.orka.core.model.TaskStatus
import com.orka.core.testing.FakeBehaviorProfileRepository
import com.orka.core.testing.FakeTaskRepository
import com.orka.core.testing.TestFixtures
import com.orka.core.testing.TestFixtures.now
import java.time.Duration
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test

class ReminderDeliveryTest {
    private val task = TestFixtures.task()
    private val profiles = FakeBehaviorProfileRepository()
    private fun minutes(n: Long): Duration = Duration.ofMinutes(n)

    @Test
    fun showsALiveReminderOnce() = runBlocking<Unit> {
        val repository = FakeTaskRepository(listOf(task), listOf(TestFixtures.reminder(reminderLabel = "Sync in 30 minutes")))
        val delivery = ReminderDelivery(repository, profiles)

        assertThat(delivery.deliver("reminder-1", now)).isEqualTo("Sync in 30 minutes")
        assertThat(repository.getReminder("reminder-1")?.status).isEqualTo(ReminderStatus.FIRED)
        assertThat(delivery.deliver("reminder-1", now)).isNull()
    }

    @Test
    fun staysSilentForUnknownRemindersAndFinishedTasks() = runBlocking<Unit> {
        val done = task.copy(status = TaskStatus.COMPLETED)
        val repository = FakeTaskRepository(listOf(done), listOf(TestFixtures.reminder()))
        val delivery = ReminderDelivery(repository, profiles)

        assertThat(delivery.deliver("nope", now)).isNull()
        assertThat(delivery.deliver("reminder-1", now)).isNull()
        assertThat(repository.getReminder("reminder-1")?.status).isEqualTo(ReminderStatus.CANCELLED)
    }

    @Test
    fun anUnansweredAlarmIsRecordedAsIgnoredWhenTheNextOneFires() = runBlocking<Unit> {
        val first = TestFixtures.reminder(id = "first", actualFireTime = now.minus(minutes(60)), status = ReminderStatus.FIRED)
        val second = TestFixtures.reminder(id = "second", scheduledTime = now)
        val repository = FakeTaskRepository(listOf(task), listOf(first, second))

        ReminderDelivery(repository, profiles).deliver("second", now)

        val event = repository.observeInteractions(task.id).first().single()
        assertThat(event.type).isEqualTo(InteractionType.IGNORE)
        assertThat(event.reminderId).isEqualTo("first")
        assertThat(profiles.getProfile().totalInteractions).isEqualTo(1)
    }

    @Test
    fun anAnsweredAlarmIsNotCalledIgnored() = runBlocking<Unit> {
        val first = TestFixtures.reminder(id = "first", actualFireTime = now.minus(minutes(60)), status = ReminderStatus.FIRED)
        val repository = FakeTaskRepository(
            listOf(task),
            listOf(first, TestFixtures.reminder(id = "second", scheduledTime = now)),
            listOf(TestFixtures.interaction(reminderId = "first", timestamp = now.minus(minutes(58)))),
        )

        ReminderDelivery(repository, profiles).deliver("second", now)

        assertThat(repository.observeInteractions(task.id).first().map { it.type }).containsExactly(InteractionType.ACKNOWLEDGE)
    }

    @Test
    fun remindersMissedWhileThePhoneWasOffCollapseIntoOneCatchUp() {
        val old = TestFixtures.reminder(id = "old", scheduledTime = now.minus(minutes(300)))
        val recent = TestFixtures.reminder(id = "recent", scheduledTime = now.minus(minutes(20)), reminderLabel = "in 2 hours")
        val inFlight = TestFixtures.reminder(id = "in-flight", scheduledTime = now.minusSeconds(5))

        val plan = planMissedReminders(listOf(old, recent, inFlight), mapOf(task.id to task), now)

        assertThat(plan.catchUp.map { it.id }).containsExactly("recent")
        assertThat(plan.catchUp.single().scheduledTime).isGreaterThan(now)
        assertThat(plan.catchUp.single().reminderLabel).isNull()
        assertThat(plan.missed.map { it.id }).containsExactly("old")
        assertThat(plan.missed.single().status).isEqualTo(ReminderStatus.MISSED)
    }

    @Test
    fun nothingIsCaughtUpForFinishedOrExpiredTasks() {
        val reminder = TestFixtures.reminder(scheduledTime = now.minus(minutes(20)))
        listOf(task.copy(status = TaskStatus.DISMISSED), task.copy(deadline = now.minus(minutes(5)))).forEach {
            val plan = planMissedReminders(listOf(reminder), mapOf(it.id to it), now)
            assertThat(plan.catchUp).isEmpty()
            assertThat(plan.missed).hasSize(1)
        }
    }
}
