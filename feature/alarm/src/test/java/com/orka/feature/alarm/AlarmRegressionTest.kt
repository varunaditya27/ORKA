package com.orka.feature.alarm

import com.google.common.truth.Truth.assertThat
import com.orka.core.model.BehaviorProfile
import com.orka.core.model.InteractionType
import com.orka.core.model.PrimitiveType
import com.orka.core.model.ReminderStatus
import com.orka.core.model.RescheduleSuggestion
import com.orka.core.model.Task
import com.orka.core.model.TaskRescheduleAdvisor
import com.orka.core.testing.FakeAlarmRegistrar
import com.orka.core.testing.FakeBehaviorProfileRepository
import com.orka.core.testing.FakeRlTrainer
import com.orka.core.testing.FakeSettingsRepository
import com.orka.core.testing.FakeTaskRepository
import com.orka.core.testing.FakeTaskRescheduleAdvisor
import com.orka.core.testing.FakeTaskSnoozeAdvisor
import com.orka.core.testing.FakeTaskSplitter
import com.orka.core.testing.MainDispatcherRule
import com.orka.core.testing.TestFixtures
import com.orka.data.execution.DefaultAlarmActionResolver
import com.orka.data.scheduler.AdaptiveSchedulerPolicy
import com.orka.data.scheduler.PreEventSchedulerPolicy
import com.orka.data.scheduler.RuleBasedSchedulerPolicy
import com.orka.data.scheduler.SchedulerOrchestrator
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlarmRegressionTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val start: Instant = Instant.now()

    private fun viewModel(
        repository: FakeTaskRepository,
        rescheduleAdvisor: TaskRescheduleAdvisor = FakeTaskRescheduleAdvisor(),
    ) = AlarmViewModel(
        taskRepository = repository,
        behaviorProfileRepository = FakeBehaviorProfileRepository(),
        actionResolver = DefaultAlarmActionResolver(),
        schedulerOrchestrator = SchedulerOrchestrator(
            ruleBased = RuleBasedSchedulerPolicy(),
            adaptive = AdaptiveSchedulerPolicy(),
            preEvent = PreEventSchedulerPolicy(),
            alarmRegistrar = FakeAlarmRegistrar(),
            taskRepository = repository,
            settingsRepository = FakeSettingsRepository(),
            rlTrainer = FakeRlTrainer(),
        ),
        taskSplitter = FakeTaskSplitter(),
        taskRescheduleAdvisor = rescheduleAdvisor,
        taskSnoozeAdvisor = FakeTaskSnoozeAdvisor(),
    )

    private fun fired(task: Task) = TestFixtures.reminder(
        id = "fired", taskId = task.id, scheduledTime = start, actualFireTime = start, status = ReminderStatus.FIRED,
    )

    @Test
    fun snoozingKeepsTheRemainingReminders() = runTest(mainDispatcherRule.dispatcher) {
        val task = TestFixtures.task(deadline = start.plus(Duration.ofHours(20)))
        val later = TestFixtures.reminder(id = "later", taskId = task.id, scheduledTime = start.plus(Duration.ofHours(19)))
        val repository = FakeTaskRepository(tasks = listOf(task), reminders = listOf(fired(task), later))
        val viewModel = viewModel(repository)
        viewModel.load("fired")
        advanceUntilIdle()
        viewModel.handleAction(InteractionType.SNOOZE_SHORT) {}
        advanceUntilIdle()

        val scheduled = repository.getAllScheduledReminders().map { it.scheduledTime }
        assertThat(scheduled).hasSize(2)
        assertThat(scheduled).contains(later.scheduledTime)
    }

    @Test
    fun reschedulingALongOverdueTaskLandsInTheFuture() = runTest(mainDispatcherRule.dispatcher) {
        val task = TestFixtures.task(deadline = start.minus(Duration.ofDays(3)))
        val repository = FakeTaskRepository(tasks = listOf(task), reminders = listOf(fired(task)))
        val viewModel = viewModel(repository)
        viewModel.load("fired")
        advanceUntilIdle()
        viewModel.handleAction(InteractionType.RESCHEDULE) {}
        advanceUntilIdle()

        assertThat(repository.getTask(task.id)!!.deadline).isGreaterThan(Instant.now())
    }

    @Test
    fun eventsAreNeverOfferedASplit() {
        val exam = TestFixtures.task(
            deadline = start.plus(Duration.ofDays(4)),
            primitiveType = PrimitiveType.EVENT,
            eventStartTime = start.plus(Duration.ofDays(4)),
            estimatedEffortMinutes = 180,
        )
        val actions = DefaultAlarmActionResolver().resolve(exam, emptyList(), start).map { it.type }
        assertThat(actions).doesNotContain(InteractionType.SPLIT_TASK)
    }

    @Test
    fun acknowledgingTheLastReminderStillLeavesOneAhead() = runTest(mainDispatcherRule.dispatcher) {
        // The button reads "I know, remind me later" after three snoozes.
        val task = TestFixtures.task(deadline = start.plus(Duration.ofHours(20)))
        val repository = FakeTaskRepository(tasks = listOf(task), reminders = listOf(fired(task)))
        val viewModel = viewModel(repository)
        viewModel.load("fired")
        advanceUntilIdle()
        viewModel.handleAction(InteractionType.ACKNOWLEDGE) {}
        advanceUntilIdle()

        assertThat(repository.getAllScheduledReminders()).isNotEmpty()
    }

    @Test
    fun aSlowSuggestionDoesNotLandOnTheNextAlarm() = runTest(mainDispatcherRule.dispatcher) {
        val first = TestFixtures.task(id = "a", deadline = start.plus(Duration.ofMinutes(20)))
        val second = TestFixtures.task(id = "b", deadline = start.plus(Duration.ofMinutes(30)))
        val repository = FakeTaskRepository(
            tasks = listOf(first, second),
            reminders = listOf(fired(first).copy(id = "ra"), fired(second).copy(id = "rb")),
        )
        val slow = object : TaskRescheduleAdvisor {
            override suspend fun suggestReschedule(task: Task, profile: BehaviorProfile): RescheduleSuggestion? {
                delay(10_000)
                return null
            }
        }
        val viewModel = viewModel(repository, slow)
        viewModel.load("ra")
        advanceTimeBy(100)
        viewModel.proposeReschedule()
        advanceTimeBy(100)
        viewModel.load("rb")
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.reminderId).isEqualTo("rb")
        assertThat(viewModel.uiState.value.rescheduleProposal).isNull()
        assertThat(viewModel.uiState.value.isHandlingAction).isFalse()
    }

    @Test
    fun responseDelayIsMeasured() = runTest(mainDispatcherRule.dispatcher) {
        val task = TestFixtures.task(deadline = start.plus(Duration.ofHours(20)))
        val repository = FakeTaskRepository(
            tasks = listOf(task),
            reminders = listOf(fired(task).copy(actualFireTime = start.minusSeconds(300))),
        )
        val viewModel = viewModel(repository)
        viewModel.load("fired")
        advanceUntilIdle()
        viewModel.handleAction(InteractionType.START_TASK) {}
        advanceUntilIdle()

        assertThat(repository.observeInteractions(task.id).first().single().responseDelaySeconds).isAtLeast(300)
    }
}
