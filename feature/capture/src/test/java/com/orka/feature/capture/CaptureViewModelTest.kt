package com.orka.feature.capture

import com.google.common.truth.Truth.assertThat
import com.orka.core.model.ClarificationReason
import com.orka.core.model.ParserContext
import com.orka.core.model.RlRecommendation
import com.orka.core.model.TaskParseResult
import com.orka.core.model.TaskParser
import com.orka.core.testing.FakeAlarmRegistrar
import com.orka.core.testing.FakeBehaviorProfileRepository
import com.orka.core.testing.FakeRlTrainer
import com.orka.core.testing.FakeSettingsRepository
import com.orka.core.testing.FakeTaskClarificationAdvisor
import com.orka.core.testing.FakeTaskDraftValidator
import com.orka.core.testing.FakeTaskParser
import com.orka.core.testing.FakeTaskRepository
import com.orka.core.testing.MainDispatcherRule
import com.orka.core.testing.TestFixtures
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
class CaptureViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun viewModel(
        parseResult: TaskParseResult,
        clarificationAdvisor: FakeTaskClarificationAdvisor = FakeTaskClarificationAdvisor(),
    ): CaptureViewModel {
        val taskRepository = FakeTaskRepository()
        return CaptureViewModel(
            parser = com.orka.core.testing.FakeTaskParser(parseResult),
            validator = FakeTaskDraftValidator(),
            taskRepository = taskRepository,
            behaviorProfileRepository = FakeBehaviorProfileRepository(),
            schedulerOrchestrator = SchedulerOrchestrator(
                ruleBased = RuleBasedSchedulerPolicy(),
                adaptive = AdaptiveSchedulerPolicy(),
                preEvent = PreEventSchedulerPolicy(),
                alarmRegistrar = FakeAlarmRegistrar(),
                taskRepository = taskRepository,
                settingsRepository = FakeSettingsRepository(),
                rlTrainer = FakeRlTrainer(),
            ),
            taskClarificationAdvisor = clarificationAdvisor,
        )
    }

    @Test
    fun analyseAppliesGemmaSuggestedDeadlineWhenClarificationNeeded() = runTest(mainDispatcherRule.dispatcher) {
        val vagueDraft = TestFixtures.taskDraft(
            rawInput = "pay bill soon",
            deadline = null,
            clarificationNeeded = true,
            clarificationReason = ClarificationReason.VAGUE_TEMPORAL_EXPRESSION,
        )
        val suggested = TestFixtures.now.plus(java.time.Duration.ofDays(2))
        val viewModel = viewModel(
            parseResult = TestFixtures.taskParseResult(draft = vagueDraft),
            clarificationAdvisor = FakeTaskClarificationAdvisor(nextDeadline = suggested),
        )

        viewModel.updateInput("pay bill soon")
        viewModel.analyse()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.smartClarificationInstant).isEqualTo(suggested)
    }

    @Test
    fun analyseLeavesSmartSuggestionNullWhenAdvisorHasNoAnswer() = runTest(mainDispatcherRule.dispatcher) {
        val vagueDraft = TestFixtures.taskDraft(
            rawInput = "pay bill soon",
            deadline = null,
            clarificationNeeded = true,
            clarificationReason = ClarificationReason.NO_DEADLINE_DETECTED,
        )
        val viewModel = viewModel(
            parseResult = TestFixtures.taskParseResult(draft = vagueDraft),
            clarificationAdvisor = FakeTaskClarificationAdvisor(nextDeadline = null),
        )

        viewModel.updateInput("pay bill soon")
        viewModel.analyse()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.smartClarificationInstant).isNull()
    }

    @Test
    fun confirmDraftIgnoresReentrantCallWhileFirstConfirmIsStillInFlight() = runTest(mainDispatcherRule.dispatcher) {
        val resolvedDraft = TestFixtures.taskDraft(
            deadline = java.time.Instant.now().plus(java.time.Duration.ofDays(2)),
            clarificationNeeded = false,
            clarificationReason = null,
        )
        val taskRepository = com.orka.core.testing.FakeTaskRepository()
        val viewModel = CaptureViewModel(
            parser = FakeTaskParser(TestFixtures.taskParseResult(draft = resolvedDraft)),
            validator = FakeTaskDraftValidator(),
            taskRepository = taskRepository,
            behaviorProfileRepository = FakeBehaviorProfileRepository(),
            schedulerOrchestrator = SchedulerOrchestrator(
                ruleBased = RuleBasedSchedulerPolicy(),
                adaptive = AdaptiveSchedulerPolicy(),
                preEvent = PreEventSchedulerPolicy(),
                alarmRegistrar = FakeAlarmRegistrar(),
                taskRepository = taskRepository,
                settingsRepository = FakeSettingsRepository(),
                rlTrainer = FakeRlTrainer(),
            ),
            taskClarificationAdvisor = FakeTaskClarificationAdvisor(),
        )

        viewModel.updateInput(resolvedDraft.rawInput)
        viewModel.analyse()
        advanceUntilIdle()

        // Simulates a rapid double-tap: both calls happen before either coroutine has run.
        viewModel.confirmDraft()
        viewModel.confirmDraft()
        advanceUntilIdle()

        assertThat(taskRepository.observeActiveTasks().first()).hasSize(1)
    }

    @Test
    fun analyseDoesNotFetchSmartSuggestionWhenClarificationNotNeeded() = runTest(mainDispatcherRule.dispatcher) {
        val resolvedDraft = TestFixtures.taskDraft(clarificationNeeded = false, clarificationReason = null)
        val advisor = FakeTaskClarificationAdvisor(nextDeadline = TestFixtures.now.plus(java.time.Duration.ofDays(1)))
        val viewModel = viewModel(
            parseResult = TestFixtures.taskParseResult(draft = resolvedDraft),
            clarificationAdvisor = advisor,
        )

        viewModel.updateInput(resolvedDraft.rawInput)
        viewModel.analyse()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.smartClarificationInstant).isNull()
    }

    @Test
    fun updateInputTruncatesPastedTextToKeepThePromptBounded() = runTest(mainDispatcherRule.dispatcher) {
        val viewModel = viewModel(parseResult = TestFixtures.taskParseResult())
        val pasted = "x".repeat(10_000)

        viewModel.updateInput(pasted)

        assertThat(viewModel.uiState.value.input.length).isEqualTo(500)
    }

    private val now: Instant = Instant.now()

    private class Setup(parser: TaskParser, trainer: FakeRlTrainer = FakeRlTrainer()) {
        val repository = FakeTaskRepository()
        val viewModel = CaptureViewModel(
            parser = parser,
            validator = FakeTaskDraftValidator(),
            taskRepository = repository,
            behaviorProfileRepository = FakeBehaviorProfileRepository(),
            schedulerOrchestrator = SchedulerOrchestrator(
                ruleBased = RuleBasedSchedulerPolicy(),
                adaptive = AdaptiveSchedulerPolicy(),
                preEvent = PreEventSchedulerPolicy(),
                alarmRegistrar = FakeAlarmRegistrar(),
                taskRepository = repository,
                settingsRepository = FakeSettingsRepository(),
                rlTrainer = trainer,
            ),
            taskClarificationAdvisor = FakeTaskClarificationAdvisor(),
        )
    }

    @Test
    fun savesThePreviewedRemindersMinusTheRemovedOnes() = runTest(mainDispatcherRule.dispatcher) {
        val trainer = FakeRlTrainer(nextRecommendation = RlRecommendation(nextReminderDelayHours = 6, confidence = 0.8f))
        val draft = TestFixtures.taskDraft(deadline = now.plus(Duration.ofDays(2)))
        val setup = Setup(FakeTaskParser(TestFixtures.taskParseResult(draft)), trainer)
        setup.viewModel.updateInput("x")
        setup.viewModel.analyse()
        advanceUntilIdle()
        val previewed = setup.viewModel.uiState.value.reminderPreviews.single()
        setup.viewModel.toggleReminderSuppression(0, previewed.first())

        // Anything that makes a second scheduling pass differ: here the policy, usually the clock.
        trainer.nextRecommendation = RlRecommendation(nextReminderDelayHours = 12, confidence = 0.8f)
        setup.viewModel.confirmDraft()
        advanceUntilIdle()

        assertThat(setup.repository.getAllScheduledReminders().map { it.scheduledTime })
            .containsExactlyElementsIn(previewed.drop(1).map { it.scheduledTime })
    }

    @Test
    fun removingEveryReminderSavesNone() = runTest(mainDispatcherRule.dispatcher) {
        val draft = TestFixtures.taskDraft(deadline = now.plus(Duration.ofDays(2)))
        val setup = Setup(FakeTaskParser(TestFixtures.taskParseResult(draft)))
        setup.viewModel.updateInput("x")
        setup.viewModel.analyse()
        advanceUntilIdle()
        setup.viewModel.uiState.value.reminderPreviews.single().forEach { setup.viewModel.toggleReminderSuppression(0, it) }
        setup.viewModel.confirmDraft()
        advanceUntilIdle()

        assertThat(setup.repository.observeActiveTasks().first()).hasSize(1)
        assertThat(setup.repository.getAllScheduledReminders()).isEmpty()
    }

    @Test
    fun editingWhileAnalysingDiscardsTheOutdatedResult() = runTest(mainDispatcherRule.dispatcher) {
        val slowParser = object : TaskParser {
            override suspend fun parse(rawInput: String, context: ParserContext): TaskParseResult {
                delay(5_000)
                return TestFixtures.taskParseResult(TestFixtures.taskDraft(rawInput = rawInput))
            }

            override suspend fun parseQuickly(rawInput: String, context: ParserContext) =
                TestFixtures.taskParseResult(TestFixtures.taskDraft(rawInput = "quick $rawInput"))
        }
        val setup = Setup(slowParser)
        setup.viewModel.updateInput("old text")
        setup.viewModel.analyse()
        advanceTimeBy(1_000)
        setup.viewModel.updateInput("new text")
        advanceUntilIdle()

        assertThat(setup.viewModel.uiState.value.draft).isNull()
        assertThat(setup.viewModel.uiState.value.isAnalyzing).isFalse()
    }

    @Test
    fun aFailingParserShowsAMessageInsteadOfCrashing() = runTest(mainDispatcherRule.dispatcher) {
        val setup = Setup(
            object : TaskParser {
                override suspend fun parse(rawInput: String, context: ParserContext): TaskParseResult = error("boom")

                override suspend fun parseQuickly(rawInput: String, context: ParserContext): TaskParseResult = error("boom")
            },
        )
        setup.viewModel.updateInput("anything")
        setup.viewModel.analyse()
        advanceUntilIdle()

        assertThat(setup.viewModel.uiState.value.isAnalyzing).isFalse()
        assertThat(setup.viewModel.uiState.value.errorMessage).isNotNull()
    }
}
