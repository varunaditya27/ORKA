package com.orka.feature.taskdetail

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.orka.core.common.TimeFormatter
import com.orka.core.common.displayName
import com.orka.core.designsystem.BarSpace
import com.orka.core.designsystem.FactRow
import com.orka.core.designsystem.LitHeader
import com.orka.core.designsystem.MoveChoices
import com.orka.core.designsystem.OrkaAbyss
import com.orka.core.designsystem.OrkaActionButton
import com.orka.core.designsystem.OrkaButtonPair
import com.orka.core.designsystem.OrkaMist
import com.orka.core.designsystem.OrkaSpacing
import com.orka.core.designsystem.OrkaSurface
import com.orka.core.designsystem.ReminderPoint
import com.orka.core.designsystem.TaskFacts
import com.orka.core.designsystem.TimeLight
import com.orka.core.designsystem.rememberDateTimePicker
import com.orka.core.designsystem.rememberNow
import com.orka.core.designsystem.silver
import com.orka.core.model.ActionEmphasis
import com.orka.core.model.BehaviorProfile
import com.orka.core.model.BehaviorProfileRepository
import com.orka.core.model.InteractionEvent
import com.orka.core.model.InteractionType
import com.orka.core.model.PrimitiveType
import com.orka.core.model.ReminderStatus
import com.orka.core.model.RescheduleSuggestion
import com.orka.core.model.SchedulingContext
import com.orka.core.model.Task
import com.orka.core.model.TaskRepository
import com.orka.core.model.TaskRescheduleAdvisor
import com.orka.core.model.TaskStatus
import com.orka.data.scheduler.SchedulerOrchestrator
import com.orka.data.scheduler.defaultRescheduleDeadline
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TaskDetailUiState(
    val task: Task? = null,
    val interactions: List<InteractionEvent> = emptyList(),
    val reminders: List<com.orka.core.model.ReminderEvent> = emptyList(),
    val isProcessingAction: Boolean = false,
    val isFindingTime: Boolean = false,
    val proposal: RescheduleSuggestion? = null,
)

@HiltViewModel
class TaskDetailViewModel @Inject constructor(
    private val taskRepository: TaskRepository,
    private val behaviorProfileRepository: BehaviorProfileRepository,
    private val schedulerOrchestrator: SchedulerOrchestrator,
    private val taskRescheduleAdvisor: TaskRescheduleAdvisor,
) : ViewModel() {
    private val taskId = MutableStateFlow<String?>(null)
    private val isProcessingAction = MutableStateFlow(false)
    private val isFindingTime = MutableStateFlow(false)
    private val proposal = MutableStateFlow<RescheduleSuggestion?>(null)
    private var findingTime: Job? = null

    val uiState = taskId.filterNotNull().flatMapLatest { id ->
        combine(
            taskRepository.observeTask(id),
            taskRepository.observeInteractions(id),
            taskRepository.observeReminders(id),
            isProcessingAction,
            combine(isFindingTime, proposal, ::Pair),
        ) { task, interactions, reminders, isProcessing, (isFinding, proposed) ->
            TaskDetailUiState(
                task = task,
                interactions = interactions,
                // The table also keeps fired and missed reminders as history.
                reminders = reminders.filter { it.status == ReminderStatus.SCHEDULED && it.scheduledTime.isAfter(Instant.now()) },
                isProcessingAction = isProcessing,
                isFindingTime = isFinding,
                proposal = proposed,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TaskDetailUiState())

    fun load(taskId: String) {
        this.taskId.value = taskId
    }

    fun markDone() {
        val task = uiState.value.task ?: return
        // Without this, a rapid double-tap could re-enter while the first call's coroutine is
        // still mid-flight, recording a duplicate MARK_DONE interaction and double-feeding the
        // behavior profile learner for a single actual tap — mirrors the guard already applied
        // to Capture's confirmDraft() and Alarm's splitTask().
        if (isProcessingAction.value) return
        dropSuggestion()
        isProcessingAction.value = true
        viewModelScope.launch {
            try {
                taskRepository.updateTaskStatus(task.id, TaskStatus.COMPLETED, Instant.now())
                schedulerOrchestrator.persistSchedule(task.id, emptyList())
                val event = InteractionEvent(taskId = task.id, type = InteractionType.MARK_DONE)
                taskRepository.recordInteraction(event)
                behaviorProfileRepository.updateFromInteraction(task, event)
            } finally {
                isProcessingAction.value = false
            }
        }
    }

    /** Works out a better time and shows it for approval; the task stays where it is until then. */
    fun suggestTime() {
        val task = uiState.value.task ?: return
        if (isProcessingAction.value || isFindingTime.value) return
        isFindingTime.value = true
        findingTime = viewModelScope.launch {
            try {
                proposal.value = suggestReschedule(task, behaviorProfileRepository.getProfile())
                    ?: RescheduleSuggestion(defaultRescheduleDeadline(task, Instant.now()), reason = "")
            } finally {
                isFindingTime.value = false
            }
        }
    }

    fun dropSuggestion() {
        findingTime?.cancel()
        isFindingTime.value = false
        proposal.value = null
    }

    fun reschedule(newDeadline: Instant) {
        val task = uiState.value.task ?: return
        if (isProcessingAction.value) return
        // The picker refuses past times, but a suggestion can be left on screen until it is one.
        if (!newDeadline.isAfter(Instant.now())) {
            dropSuggestion()
            suggestTime()
            return
        }
        isProcessingAction.value = true
        findingTime?.cancel()
        viewModelScope.launch {
            try {
                val updatedTask = schedulerOrchestrator.reschedule(
                    task = task,
                    newDeadline = newDeadline,
                    profile = behaviorProfileRepository.getProfile(),
                    history = uiState.value.interactions,
                )
                // Without this, a reschedule initiated from TaskDetail (unlike the same action on
                // the Alarm screen) would never show up in this task's Activity timeline and would
                // never feed the behavior profile / RL trainer.
                val event = InteractionEvent(taskId = updatedTask.id, type = InteractionType.RESCHEDULE)
                taskRepository.recordInteraction(event)
                behaviorProfileRepository.updateFromInteraction(updatedTask, event)
                dropSuggestion()
            } finally {
                isProcessingAction.value = false
            }
        }
    }

    private suspend fun suggestReschedule(task: Task, profile: BehaviorProfile): RescheduleSuggestion? = try {
        taskRescheduleAdvisor.suggestReschedule(task, profile)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Undoes finishing or cancelling, and plans fresh reminders for whatever time is left. */
    fun reopen() {
        val task = uiState.value.task ?: return
        if (isProcessingAction.value) return
        isProcessingAction.value = true
        viewModelScope.launch {
            try {
                val now = Instant.now()
                val reopened = taskRepository.upsertTask(task.copy(status = TaskStatus.PENDING, completedAt = null, updatedAt = now))
                val reminders = if (reopened.deadline.isAfter(now)) {
                    schedulerOrchestrator.schedule(
                        reopened,
                        SchedulingContext(behaviorProfileRepository.getProfile(), uiState.value.interactions, now),
                    ).second
                } else {
                    emptyList()
                }
                schedulerOrchestrator.persistSchedule(reopened.id, reminders)
            } finally {
                isProcessingAction.value = false
            }
        }
    }

    fun dismissTask() {
        val task = uiState.value.task ?: return
        if (isProcessingAction.value) return
        dropSuggestion()
        isProcessingAction.value = true
        viewModelScope.launch {
            try {
                taskRepository.updateTaskStatus(task.id, TaskStatus.DISMISSED, Instant.now())
                schedulerOrchestrator.persistSchedule(task.id, emptyList())
                val event = InteractionEvent(taskId = task.id, type = InteractionType.DISMISS_TASK)
                taskRepository.recordInteraction(event)
                behaviorProfileRepository.updateFromInteraction(task, event)
            } finally {
                isProcessingAction.value = false
            }
        }
    }
}

@Composable
fun TaskDetailRoute(
    taskId: String,
    onBack: () -> Unit,
    viewModel: TaskDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(taskId) { viewModel.load(taskId) }
    val now by rememberNow()

    OrkaSurface {
        val task = state.task
        LazyColumn(
            Modifier
                .fillMaxSize()
                .background(OrkaAbyss),
        ) {
            item(key = "hero") { TaskHero(task, now, onBack) }
            if (task == null) return@LazyColumn

            item(key = "actions") {
                if (task.isOpen) TaskActions(task, state, viewModel) else ClosedActions(state, viewModel)
            }
            item(key = "facts") {
                TaskFacts(
                    task.category,
                    task.estimatedEffortMinutes,
                    Modifier.animateItem().padding(horizontal = OrkaSpacing.edge, vertical = OrkaSpacing.sm),
                    kind = task.preEventProfile?.displayName().takeIf { task.primitiveType == PrimitiveType.EVENT },
                )
            }
            if (task.isOpen) {
                item(key = "reminders title") { SectionTitle("Reminders", Modifier.animateItem()) }
                if (state.reminders.isEmpty()) {
                    item(key = "no reminders") { Quiet("None left", Modifier.animateItem()) }
                }
                itemsIndexed(state.reminders, key = { _, it -> it.id }) { index, reminder ->
                    ReminderPoint(
                        title = TimeFormatter.formatInstant(reminder.scheduledTime),
                        detail = null,
                        isFirst = index == 0,
                        isLast = index == state.reminders.lastIndex,
                        modifier = Modifier.animateItem().padding(horizontal = OrkaSpacing.md),
                        // The same scale as the tasks: brighter the closer to the deadline.
                        color = TimeLight.at(Duration.between(reminder.scheduledTime, task.deadline).abs()).edge,
                    )
                }
            }
            if (state.interactions.isNotEmpty()) {
                item(key = "activity title") { SectionTitle("Activity", Modifier.animateItem()) }
                items(state.interactions, key = { it.id }) { event ->
                    FactRow(
                        activityLabel(event.type),
                        TimeFormatter.formatInstant(event.timestamp),
                        Modifier.animateItem().padding(horizontal = OrkaSpacing.edge, vertical = OrkaSpacing.sm),
                        valueColor = OrkaMist,
                    )
                }
            }
            item(key = "end") { BarSpace() }
        }
    }
}

private val Task.isOpen get() = status != TaskStatus.COMPLETED && status != TaskStatus.DISMISSED

/** The countdown, on the same light as the task had in the list. */
@Composable
private fun TaskHero(task: Task?, now: Instant, onBack: () -> Unit) {
    val back: @Composable () -> Unit = {
        IconButton(onClick = onBack, modifier = Modifier.padding(start = OrkaSpacing.sm, top = OrkaSpacing.sm)) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
        }
    }
    // Gone in a blink; drawing any light for it would only make the real one jump into place.
    if (task == null) {
        Box(Modifier.statusBarsPadding()) { back() }
        return
    }
    val left = Duration.between(now, task.deadline)
    // Finishing or cancelling a task puts its light out.
    LitHeader(if (task.isOpen) TimeLight.fill(left) else 0f, TimeLight.at(left)) {
        back()
        Column(Modifier.padding(horizontal = OrkaSpacing.edge).padding(top = OrkaSpacing.sm)) {
            Text(task.title, style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(OrkaSpacing.md))
            AnimatedContent(
                targetState = task.status.takeIf { !task.isOpen },
                transitionSpec = { (fadeIn(tween(260, 120)) + slideInVertically { it / 3 }) togetherWith fadeOut(tween(120)) },
                label = "outcome",
            ) { closed ->
                Column {
                    Text(
                        when (closed) {
                            TaskStatus.COMPLETED -> "Done"
                            TaskStatus.DISMISSED -> "Cancelled"
                            else -> TimeFormatter.humanizeDuration(left.abs()) + if (left.isNegative) " late" else ""
                        },
                        style = silver(MaterialTheme.typography.displayMedium.let { it.copy(fontSize = it.fontSize * 1.2f, lineHeight = it.lineHeight * 1.15f) }),
                    )
                    Text(
                        when {
                            closed != null -> TimeFormatter.formatInstant(task.completedAt ?: task.updatedAt)
                            task.primitiveType == PrimitiveType.EVENT -> "Starts ${TimeFormatter.formatInstant(task.deadline)}"
                            else -> "Due ${TimeFormatter.formatInstant(task.deadline)}"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun TaskActions(task: Task, state: TaskDetailUiState, viewModel: TaskDetailViewModel, modifier: Modifier = Modifier) {
    val pickTime = rememberDateTimePicker(viewModel::reschedule)
    val moving = state.isFindingTime || state.proposal != null
    BackHandler(enabled = moving, onBack = viewModel::dropSuggestion)
    AnimatedContent(
        targetState = moving,
        modifier = modifier,
        transitionSpec = { (fadeIn(tween(220, 90)) + slideInVertically(tween(260)) { it / 8 }) togetherWith fadeOut(tween(90)) },
        label = "actions",
    ) { showMove ->
        Column(
            Modifier.padding(horizontal = OrkaSpacing.edge, vertical = OrkaSpacing.md),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (showMove) {
                MoveChoices(
                    suggested = state.proposal?.newDeadline,
                    reason = state.proposal?.reason.orEmpty(),
                    pickFrom = task.deadline,
                    enabled = !state.isProcessingAction,
                    onMove = viewModel::reschedule,
                    onBack = viewModel::dropSuggestion,
                )
            } else {
                OrkaActionButton("Mark done", ActionEmphasis.PRIMARY, enabled = !state.isProcessingAction, onClick = viewModel::markDone)
                OrkaButtonPair(
                    first = { OrkaActionButton("Suggest a time", ActionEmphasis.SECONDARY, it, enabled = !state.isProcessingAction, onClick = viewModel::suggestTime) },
                    second = {
                        OrkaActionButton("Pick a time", ActionEmphasis.SECONDARY, it, enabled = !state.isProcessingAction) {
                            pickTime(maxOf(task.deadline, Instant.now()).atZone(ZoneId.systemDefault()))
                        }
                    },
                )
                OrkaActionButton("Cancel task", ActionEmphasis.TERTIARY, enabled = !state.isProcessingAction, onClick = viewModel::dismissTask)
            }
        }
    }
}

/** One tap ends a task, so one tap has to be able to bring it back. */
@Composable
private fun ClosedActions(state: TaskDetailUiState, viewModel: TaskDetailViewModel) {
    OrkaActionButton(
        "Reopen",
        ActionEmphasis.SECONDARY,
        Modifier.padding(horizontal = OrkaSpacing.edge, vertical = OrkaSpacing.md),
        enabled = !state.isProcessingAction,
        onClick = viewModel::reopen,
    )
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier
            .padding(start = OrkaSpacing.edge, end = OrkaSpacing.edge, top = OrkaSpacing.lg, bottom = OrkaSpacing.sm)
            .semantics { heading() },
        style = MaterialTheme.typography.headlineSmall,
    )
}

@Composable
private fun Quiet(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(horizontal = OrkaSpacing.edge), style = MaterialTheme.typography.bodyLarge, color = OrkaMist)
}

private fun activityLabel(type: InteractionType): String = when (type) {
    InteractionType.START_TASK -> "Started"
    InteractionType.SNOOZE_SHORT, InteractionType.SNOOZE_LONG, InteractionType.SNOOZE_CUSTOM -> "Snoozed"
    InteractionType.MARK_DONE -> "Marked done"
    InteractionType.RESCHEDULE -> "Moved"
    InteractionType.SPLIT_TASK -> "Split in two"
    InteractionType.ACKNOWLEDGE -> "Seen"
    InteractionType.IGNORE -> "Missed"
    InteractionType.DISMISS_TASK -> "Cancelled"
}
