package com.orka.feature.alarm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.orka.core.common.TimeFormatter
import com.orka.core.common.UrgencyTier
import com.orka.core.common.UrgencyCalculator
import com.orka.core.common.displayName
import com.orka.core.designsystem.AlarmBackground
import com.orka.core.designsystem.OrkaActionButton
import com.orka.core.designsystem.OrkaEyebrow
import com.orka.core.designsystem.launchOrkaDateTimePicker
import com.orka.core.model.ActionEmphasis
import com.orka.core.model.AlarmActionOption
import com.orka.core.model.AlarmActionResolver
import com.orka.core.model.BehaviorProfileRepository
import com.orka.core.model.InteractionEvent
import com.orka.core.model.InteractionType
import com.orka.core.model.RescheduleSuggestion
import com.orka.core.model.Task
import com.orka.core.model.TaskRepository
import com.orka.core.model.TaskRescheduleAdvisor
import com.orka.core.model.TaskSnoozeAdvisor
import com.orka.core.model.TaskSplitter
import com.orka.core.model.TaskStatus
import com.orka.data.scheduler.SchedulerOrchestrator
import com.orka.data.scheduler.clampSnooze
import com.orka.data.scheduler.defaultRescheduleDeadline
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val DEFAULT_SNOOZE_DURATIONS = mapOf(
    InteractionType.SNOOZE_SHORT to Duration.ofMinutes(30),
    InteractionType.SNOOZE_LONG to Duration.ofHours(3),
    InteractionType.SNOOZE_CUSTOM to Duration.ofHours(6),
)

data class AlarmUiState(
    val task: Task? = null,
    val reminderId: String? = null,
    val reminderLabel: String? = null,
    val actions: List<AlarmActionOption> = emptyList(),
    val history: List<InteractionEvent> = emptyList(),
    val isProcessingSplit: Boolean = false,
    val isHandlingAction: Boolean = false,
    val snoozeDurations: Map<InteractionType, Duration> = DEFAULT_SNOOZE_DURATIONS,
    val firedAt: Instant? = null,
    val isPreparingReschedule: Boolean = false,
    val rescheduleProposal: RescheduleSuggestion? = null,
    // The reminder or its task no longer exists: there is nothing to show or act on.
    val isUnavailable: Boolean = false,
)

@HiltViewModel
class AlarmViewModel @Inject constructor(
    private val taskRepository: TaskRepository,
    private val behaviorProfileRepository: BehaviorProfileRepository,
    private val actionResolver: AlarmActionResolver,
    private val schedulerOrchestrator: SchedulerOrchestrator,
    private val taskSplitter: TaskSplitter,
    private val taskRescheduleAdvisor: TaskRescheduleAdvisor,
    private val taskSnoozeAdvisor: TaskSnoozeAdvisor,
) : ViewModel() {
    private val _uiState = MutableStateFlow(AlarmUiState())
    val uiState = _uiState.asStateFlow()

    fun load(reminderId: String) {
        viewModelScope.launch {
            val reminder = taskRepository.getReminder(reminderId)
            val task = reminder?.let { taskRepository.getTask(it.taskId) }
            if (reminder == null || task == null) {
                _uiState.value = AlarmUiState(reminderId = reminderId, isUnavailable = true)
                return@launch
            }
            val history = taskRepository.observeInteractions(task.id).first()
            val actions = actionResolver.resolve(task, history, Instant.now())
            // Show the full-screen interrupt immediately with fixed default durations — never
            // delay it waiting on the model. If Gemma comes back with a better-fitting duration
            // shortly after, refine the button label and the duration actually used, in place.
            _uiState.value = AlarmUiState(
                task = task,
                reminderId = reminderId,
                reminderLabel = reminder.reminderLabel,
                actions = withSnoozeLabels(actions, DEFAULT_SNOOZE_DURATIONS),
                history = history,
                snoozeDurations = DEFAULT_SNOOZE_DURATIONS,
                firedAt = reminder.actualFireTime,
            )

            actions.forEach { action ->
                val isLongSnooze = when (action.type) {
                    InteractionType.SNOOZE_SHORT -> false
                    InteractionType.SNOOZE_LONG -> true
                    else -> return@forEach
                }
                launch {
                    val suggestedMinutes = suggestionOrNull {
                        taskSnoozeAdvisor.suggestSnoozeMinutes(task, isLongSnooze)
                    } ?: return@launch
                    // AlarmActivity is singleTop: a second alarm can call load() again with a
                    // different reminderId while this suggestion is still in flight. Applying it
                    // to whatever's now in state would corrupt the newer task's UI with the
                    // wrong task's suggestion.
                    if (_uiState.value.reminderId != reminderId) return@launch
                    // Clamped here too, so the button never promises longer than the snooze will be.
                    val now = Instant.now()
                    val effective = Duration.between(now, clampSnooze(task, now, Duration.ofMinutes(suggestedMinutes.toLong())))
                    val updatedDurations = _uiState.value.snoozeDurations + (action.type to effective)
                    _uiState.value = _uiState.value.copy(
                        actions = withSnoozeLabels(_uiState.value.actions, updatedDurations),
                        snoozeDurations = updatedDurations,
                    )
                }
            }
        }
    }

    private fun withSnoozeLabels(
        actions: List<AlarmActionOption>,
        durations: Map<InteractionType, Duration>,
    ): List<AlarmActionOption> = actions.map { action ->
        durations[action.type]?.let { duration ->
            action.copy(label = "Snooze ${TimeFormatter.humanizeDuration(duration)}")
        } ?: action
    }

    /**
     * Works out where "Change deadline" would move the task and shows it for approval, rather than
     * moving it and closing the screen before the user has seen the new date.
     */
    fun proposeReschedule() {
        val state = _uiState.value
        val task = state.task ?: return
        if (state.isHandlingAction) return
        _uiState.value = state.copy(isHandlingAction = true, isPreparingReschedule = true)
        viewModelScope.launch {
            try {
                val suggestion = suggestReschedule(task)
                updateIfStillShowing(state.reminderId) {
                    it.copy(
                        rescheduleProposal = suggestion
                            ?: RescheduleSuggestion(defaultRescheduleDeadline(task, Instant.now()), reason = "Same time, next available day"),
                    )
                }
            } finally {
                updateIfStillShowing(state.reminderId) { it.copy(isHandlingAction = false, isPreparingReschedule = false) }
            }
        }
    }

    /**
     * The activity is singleTop, so another alarm can take over the screen while an action on this
     * one is still running. Its outcome must not leak into the newer alarm's state.
     */
    private inline fun updateIfStillShowing(reminderId: String?, transform: (AlarmUiState) -> AlarmUiState) {
        if (_uiState.value.reminderId == reminderId) _uiState.value = transform(_uiState.value)
    }

    fun cancelReschedule() {
        _uiState.value = _uiState.value.copy(rescheduleProposal = null)
    }

    // Prefer a deadline that respects the user's productive hours over repeating the time of day
    // that was already missed once.
    private suspend fun suggestReschedule(task: Task): RescheduleSuggestion? =
        suggestionOrNull { taskRescheduleAdvisor.suggestReschedule(task, behaviorProfileRepository.getProfile()) }

    fun handleAction(type: InteractionType, newDeadline: Instant? = null, onComplete: () -> Unit) {
        val state = _uiState.value
        val task = state.task ?: return
        // Without this, a rapid double-tap (or tapping two different action buttons before the
        // first's onComplete()/activity-finish takes effect) could re-enter this function while
        // the first call is still mid-flight, double-recording the interaction event and, for
        // MARK_DONE/DISMISS_TASK/RESCHEDULE, double-applying the underlying task mutation —
        // mirrors the guard already applied to Capture's confirmDraft() and TaskDetail's actions.
        if (state.isHandlingAction) return
        _uiState.value = state.copy(isHandlingAction = true)
        // Taken at the tap: the model can take a while, and that wait isn't the user's.
        val respondedAt = Instant.now()
        viewModelScope.launch {
            try {
                when (type) {
                    InteractionType.START_TASK -> taskRepository.updateTaskStatus(task.id, TaskStatus.ACTIVE)

                    InteractionType.MARK_DONE -> {
                        taskRepository.updateTaskStatus(task.id, TaskStatus.COMPLETED, respondedAt)
                        schedulerOrchestrator.persistSchedule(task.id, emptyList())
                    }

                    InteractionType.RESCHEDULE -> schedulerOrchestrator.reschedule(
                        task = task,
                        newDeadline = newDeadline
                            ?: suggestReschedule(task)?.newDeadline
                            ?: defaultRescheduleDeadline(task, Instant.now()),
                        profile = behaviorProfileRepository.getProfile(),
                        history = state.history,
                    )

                    InteractionType.SNOOZE_SHORT,
                    InteractionType.SNOOZE_LONG,
                    InteractionType.SNOOZE_CUSTOM,
                    -> {
                        val duration = state.snoozeDurations[type] ?: DEFAULT_SNOOZE_DURATIONS.getValue(type)
                        schedulerOrchestrator.snooze(task, clampSnooze(task, respondedAt, duration))
                    }

                    InteractionType.SPLIT_TASK -> {
                        _uiState.value = _uiState.value.copy(isProcessingSplit = true)
                        splitTask(task)
                    }

                    InteractionType.DISMISS_TASK -> {
                        taskRepository.updateTaskStatus(task.id, TaskStatus.DISMISSED, respondedAt)
                        schedulerOrchestrator.persistSchedule(task.id, emptyList())
                    }

                    // After repeated snoozes this button reads "I know, remind me later", so there
                    // has to be a later. A no-op while other reminders are still planned.
                    InteractionType.ACKNOWLEDGE -> schedulerOrchestrator.ensureFollowUp(
                        task,
                        DEFAULT_SNOOZE_DURATIONS.getValue(InteractionType.SNOOZE_LONG),
                    )

                    InteractionType.IGNORE -> Unit
                }

                val event = InteractionEvent(
                    taskId = task.id,
                    reminderId = state.reminderId,
                    type = type,
                    timestamp = respondedAt,
                    responseDelaySeconds = state.firedAt
                        ?.let { Duration.between(it, respondedAt).seconds.coerceAtLeast(0) } ?: 0,
                )
                taskRepository.recordInteraction(event)
                behaviorProfileRepository.updateFromInteraction(task, event)
                onComplete()
            } finally {
                updateIfStillShowing(state.reminderId) { it.copy(isHandlingAction = false, isProcessingSplit = false) }
            }
        }
    }

    /**
     * Breaks a large task into two smaller, independently-scheduled follow-ups instead of one
     * intimidating block. Prefers [TaskSplitter] for a breakdown specific to what the task
     * actually is (e.g. "Gather data and outline" / "Write and format final report" rather than
     * generic "Part 1"/"Part 2") and falls back to a mechanical even split — exactly like
     * [com.orka.core.model.TaskParser] falls back to regex parsing — whenever the model isn't
     * ready or its suggestion doesn't parse. Either way: the first half is due at the midpoint
     * between now and the original deadline (its own earlier pressure), the second half keeps
     * the original deadline. The original task is retired (DISMISSED, reminders cancelled) only after
     * both parts are saved, so an interruption can leave a duplicate but never lose the task. It's
     * then represented by the two parts, which share [Task.linkedEntityId] so TaskDetail/
     * Archive can still show them as related — reusing the task's existing link id rather than
     * minting a new one if it already had one (e.g. it was itself a DERIVED_TASK_EVENT prep-task
     * half), so splitting doesn't silently sever that relationship.
     */
    private suspend fun splitTask(task: Task) {
        val totalEffort = task.estimatedEffortMinutes.coerceAtLeast(2)
        val suggestion = suggestionOrNull { taskSplitter.suggestSplit(task) }
        // Read after the model has answered: that can take minutes on a cold load.
        val now = Instant.now()

        val firstTitle: String
        val firstEffort: Int
        val secondTitle: String
        val secondEffort: Int
        if (suggestion != null) {
            firstTitle = suggestion.firstTitle
            firstEffort = suggestion.firstEffortMinutes
            secondTitle = suggestion.secondTitle
            secondEffort = suggestion.secondEffortMinutes
        } else {
            firstEffort = (totalEffort / 2).coerceAtLeast(1)
            firstTitle = "${task.title} — part 1"
            secondEffort = totalEffort - firstEffort
            secondTitle = "${task.title} — part 2"
        }

        val remaining = Duration.between(now, task.deadline)
        val midpointOffset = if (remaining.isNegative || remaining.isZero) Duration.ZERO else remaining.dividedBy(2)
        val midpointDeadline = now.plus(midpointOffset).coerceAtMost(task.deadline)

        val linkId = task.linkedEntityId ?: UUID.randomUUID().toString()
        val firstPart = task.copy(
            id = UUID.randomUUID().toString(),
            title = firstTitle,
            deadline = midpointDeadline,
            eventStartTime = null,
            estimatedEffortMinutes = firstEffort,
            status = TaskStatus.PENDING,
            linkedEntityId = linkId,
            urgencyScore = UrgencyCalculator.urgencyScore(midpointDeadline, now, firstEffort),
            createdAt = now,
            updatedAt = now,
            completedAt = null,
        )
        val secondPart = task.copy(
            id = UUID.randomUUID().toString(),
            title = secondTitle,
            deadline = task.deadline,
            eventStartTime = null,
            estimatedEffortMinutes = secondEffort,
            status = TaskStatus.PENDING,
            linkedEntityId = linkId,
            urgencyScore = UrgencyCalculator.urgencyScore(task.deadline, now, secondEffort),
            createdAt = now,
            updatedAt = now,
            completedAt = null,
        )

        val profile = behaviorProfileRepository.getProfile()
        listOf(firstPart, secondPart).forEach { part ->
            val saved = taskRepository.upsertTask(part)
            val (_, reminders) = schedulerOrchestrator.schedule(
                saved,
                com.orka.core.model.SchedulingContext(profile = profile, interactionHistory = emptyList(), now = now),
            )
            schedulerOrchestrator.persistSchedule(saved.id, reminders)
        }

        schedulerOrchestrator.persistSchedule(task.id, emptyList())
        taskRepository.updateTaskStatus(task.id, TaskStatus.DISMISSED, now)
    }
}

/** Model suggestions are optional extras: a failure means "no suggestion", a cancellation doesn't. */
private suspend fun <T> suggestionOrNull(block: suspend () -> T?): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

@Composable
fun AlarmRoute(
    reminderId: String,
    // Receives the reminder that was dealt with, which may no longer be the one on screen.
    onComplete: (reminderId: String) -> Unit,
    viewModel: AlarmViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(reminderId) { viewModel.load(reminderId) }
    val shownReminderId = state.reminderId.orEmpty()
    val onHandled = { onComplete(shownReminderId) }
    LaunchedEffect(state.isUnavailable, shownReminderId) { if (state.isUnavailable) onHandled() }
    val context = LocalContext.current
    // Splitting via Gemma can take a few seconds; backing out mid-flight (ViewModel gets
    // cleared, cancelling the in-progress coroutine) could orphan a half-completed split —
    // e.g. the original marked DISMISSED but only one of the two new parts created. Swallow
    // back presses for that narrow window instead.
    androidx.activity.compose.BackHandler(enabled = state.isProcessingSplit) {}
    val task = state.task
    val anchor = task?.let { if (it.primitiveType == com.orka.core.model.PrimitiveType.EVENT) it.eventStartTime ?: it.deadline else it.deadline }
    val tier = anchor?.let { UrgencyCalculator.tier(it, Instant.now()) } ?: UrgencyTier.CALM

    AlarmBackground(tier = tier) {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier
                .fillMaxSize()
                // The activity draws edge to edge; keep text and buttons clear of the system bars.
                .safeDrawingPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            androidx.compose.foundation.layout.Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                OrkaEyebrow("ORKA")
                Text(
                    task?.title ?: "Loading...",
                    style = MaterialTheme.typography.displayLarge,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
                state.reminderLabel?.let {
                    Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                task?.let {
                    val effectiveAnchor = if (it.primitiveType == com.orka.core.model.PrimitiveType.EVENT) {
                        it.eventStartTime ?: it.deadline
                    } else {
                        it.deadline
                    }
                    val delta = Duration.between(Instant.now(), effectiveAnchor)
                    val dueText = if (delta.isNegative) {
                        "Overdue by ${TimeFormatter.humanizeDuration(delta.abs())}"
                    } else {
                        if (it.primitiveType == com.orka.core.model.PrimitiveType.EVENT) {
                            "Starts in ${TimeFormatter.humanizeDuration(delta)}"
                        } else {
                            "Due in ${TimeFormatter.humanizeDuration(delta)}"
                        }
                    }
                    Text(
                        dueText,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(it.category.displayName(), style = MaterialTheme.typography.labelMedium)
                }
            }

            androidx.compose.foundation.layout.Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val proposal = state.rescheduleProposal
                if (proposal != null) {
                    Text(proposal.reason, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OrkaActionButton(
                        text = "Move to ${TimeFormatter.formatInstant(proposal.newDeadline)}",
                        emphasis = ActionEmphasis.PRIMARY,
                        enabled = !state.isHandlingAction,
                        onClick = { viewModel.handleAction(InteractionType.RESCHEDULE, proposal.newDeadline, onHandled) },
                    )
                    OrkaActionButton(
                        text = "Pick date & time",
                        emphasis = ActionEmphasis.SECONDARY,
                        enabled = !state.isHandlingAction,
                        onClick = {
                            launchOrkaDateTimePicker(context, proposal.newDeadline.atZone(ZoneId.systemDefault())) { picked ->
                                if (picked.isAfter(Instant.now())) {
                                    viewModel.handleAction(InteractionType.RESCHEDULE, picked, onHandled)
                                }
                            }
                        },
                    )
                    OrkaActionButton(
                        text = "Back",
                        emphasis = ActionEmphasis.TERTIARY,
                        enabled = !state.isHandlingAction,
                        onClick = viewModel::cancelReschedule,
                    )
                } else if (state.isPreparingReschedule) {
                    Text(
                        "Finding a better time...",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (state.isProcessingSplit) {
                    // Same reasoning as Capture's analysing indicator: the model is warmed up at
                    // app startup, but a genuine cold load (e.g. the process was only just started
                    // to show this alarm) can still take real-device-observed minutes rather than
                    // seconds — and this screen's BackHandler blocks back-press the whole time, so
                    // a silent "Breaking this down..." with no elapsed context is worse here than
                    // on Capture, not better.
                    var elapsedSeconds by remember { mutableIntStateOf(0) }
                    LaunchedEffect(state.isProcessingSplit) {
                        elapsedSeconds = 0
                        while (true) {
                            delay(1_000)
                            elapsedSeconds++
                        }
                    }
                    Text(
                        text = if (elapsedSeconds < 5) {
                            "Breaking this down..."
                        } else {
                            "Breaking this down... the on-device model can take a couple of " +
                                "minutes the first time it loads (${elapsedSeconds}s so far)."
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    state.actions.forEach { action ->
                        OrkaActionButton(
                            text = action.label,
                            emphasis = action.emphasis,
                            enabled = !state.isHandlingAction,
                            onClick = {
                                if (action.requiresInput) {
                                    viewModel.proposeReschedule()
                                } else {
                                    viewModel.handleAction(action.type, onComplete = onHandled)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
