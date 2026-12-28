package com.orka.feature.alarm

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.orka.core.common.TimeFormatter
import com.orka.core.common.UrgencyCalculator
import com.orka.core.designsystem.OnLight
import com.orka.core.designsystem.OrkaAbyss
import com.orka.core.designsystem.OrkaActionButton
import com.orka.core.designsystem.OrkaButtonPair
import com.orka.core.designsystem.OrkaSpacing
import com.orka.core.designsystem.TimeLight
import com.orka.core.designsystem.fadingEnd
import com.orka.core.designsystem.litField
import com.orka.core.designsystem.rememberDateTimePicker
import com.orka.core.designsystem.rememberNow
import com.orka.core.designsystem.rememberPulse
import com.orka.core.designsystem.silver
import com.orka.core.model.ActionEmphasis
import com.orka.core.model.AlarmActionOption
import com.orka.core.model.AlarmActionResolver
import com.orka.core.model.BehaviorProfileRepository
import com.orka.core.model.InteractionEvent
import com.orka.core.model.InteractionType
import com.orka.core.model.PrimitiveType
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
                            ?: RescheduleSuggestion(defaultRescheduleDeadline(task, Instant.now()), reason = ""),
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

                    // After repeated snoozes this button reads "Remind me later", so there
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
            firstTitle = "${task.title}, part 1"
            secondEffort = totalEffort - firstEffort
            secondTitle = "${task.title}, part 2"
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
    // Splitting via Gemma can take a while; backing out mid-flight clears the ViewModel and cancels
    // the coroutine, which could leave a half-finished split behind. Swallow back until it's done.
    androidx.activity.compose.BackHandler(enabled = state.isProcessingSplit) {}
    val now by rememberNow()
    val task = state.task

    val left = task?.let { Duration.between(now, it.anchor) }

    // Too low for one above the other (a phone on its side): what it is on the left, what to do on the right.
    val sideBySide = LocalConfiguration.current.screenHeightDp < 480
    val message: @Composable (Modifier) -> Unit = { modifier ->
        val scroll = rememberScrollState()
        // The buttons keep their room whatever the screen and text size; the message scrolls.
        Box(modifier.fadingEnd(scroll).verticalScroll(scroll)) {
            if (task != null && left != null) AlarmMessage(task, left)
        }
    }
    Box(Modifier.fillMaxSize().background(OrkaAbyss)) {
        if (left != null) AlarmLight(left, sideBySide)
        // The activity draws edge to edge; keep text and buttons clear of the system bars.
        val room = Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = OrkaSpacing.edge, vertical = OrkaSpacing.lg)
        OnLight {
            if (sideBySide) {
                Row(room, horizontalArrangement = Arrangement.spacedBy(OrkaSpacing.xl), verticalAlignment = Alignment.CenterVertically) {
                    message(Modifier.weight(1f))
                    Box(Modifier.weight(1f).verticalScroll(rememberScrollState())) { AlarmActions(state, viewModel, onHandled) }
                }
            } else {
                Column(room, verticalArrangement = Arrangement.spacedBy(OrkaSpacing.md)) {
                    message(Modifier.weight(1f).fillMaxWidth())
                    AlarmActions(state, viewModel, onHandled)
                }
            }
        }
    }
}

/** How much of the screen is lit is how little time is left. Breathes slightly while it rings. */
@Composable
private fun AlarmLight(left: Duration, sideBySide: Boolean) {
    val fill = TimeLight.fill(left)
    val pulse = if (fill < 1f) rememberPulse(0f, 0.035f, 2_600) else null
    Box(
        Modifier
            .fillMaxSize()
            .litField({ fill - (pulse?.value ?: 0f) }, TimeLight.at(left))
            // The buttons stand in the dark, clear of the edge of the light.
            .background(
                if (sideBySide) {
                    Brush.horizontalGradient(0.4f to Color.Transparent, 0.56f to OrkaAbyss.copy(alpha = 0.9f), 1f to OrkaAbyss)
                } else {
                    Brush.verticalGradient(0.42f to Color.Transparent, 0.74f to OrkaAbyss.copy(alpha = 0.94f), 1f to OrkaAbyss)
                },
            ),
    )
}

private val Task.anchor: Instant
    get() = if (primitiveType == PrimitiveType.EVENT) eventStartTime ?: deadline else deadline

@Composable
private fun AlarmMessage(task: Task, left: Duration) {
    val (number, unit) = countAndUnit(left)
    // As large as the screen allows, and no larger for large text: it is already as big as it gets.
    val screen = LocalConfiguration.current
    val height = minOf(140f, screen.screenHeightDp * if (screen.screenHeightDp < 480) 0.3f else 0.18f, (screen.screenWidthDp - 48) / (number.length * 0.62f))
    val size = with(LocalDensity.current) { height.dp.toSp() }
    Column {
        Text(
            number,
            // Digits leave a deep empty margin in their line; at this size it would push the unit away.
            Modifier.layout { measurable, constraints ->
                val line = measurable.measure(constraints)
                val margin = (line.height * 0.15f).toInt()
                layout(line.width, line.height - margin * 2) { line.place(0, -margin) }
            },
            softWrap = false,
            style = silver(MaterialTheme.typography.displayLarge.copy(fontSize = size, lineHeight = size * 0.65f, letterSpacing = (-0.03).em)),
        )
        Text(unit, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(OrkaSpacing.md))
        Text(
            task.title,
            style = if (screen.screenHeightDp < 640 || task.title.length > 60) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.displaySmall,
        )
    }
}

/** "45" and "minutes left": the number fills the screen, so its unit is spelled out beside it. */
internal fun countAndUnit(left: Duration): Pair<String, String> {
    val minutes = left.abs().toMinutes()
    if (minutes == 0L) return "Now" to "it\u2019s due"
    val (count, unit) = when {
        minutes >= 48 * 60 -> minutes / (24 * 60) to "day"
        minutes >= 60 -> minutes / 60 to "hour"
        else -> minutes to "minute"
    }
    return "$count" to unit + (if (count == 1L) "" else "s") + if (left.isNegative) " late" else " left"
}

private enum class ActionPanel { CHOICES, FINDING_TIME, PROPOSAL, SPLITTING }

@Composable
private fun AlarmActions(state: AlarmUiState, viewModel: AlarmViewModel, onHandled: () -> Unit) {
    val panel = when {
        state.isProcessingSplit -> ActionPanel.SPLITTING
        state.rescheduleProposal != null -> ActionPanel.PROPOSAL
        state.isPreparingReschedule -> ActionPanel.FINDING_TIME
        else -> ActionPanel.CHOICES
    }
    AnimatedContent(
        targetState = panel,
        transitionSpec = { (fadeIn(tween(220, 90)) + slideInVertically(tween(260)) { it / 8 }) togetherWith fadeOut(tween(90)) },
        contentAlignment = Alignment.BottomCenter,
        label = "alarm actions",
    ) { shown ->
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (shown) {
                ActionPanel.CHOICES -> AlarmChoices(state, viewModel, onHandled)
                ActionPanel.FINDING_TIME -> Text("Finding a time...", style = MaterialTheme.typography.headlineSmall)
                ActionPanel.PROPOSAL -> RescheduleChoices(state, viewModel, onHandled)
                ActionPanel.SPLITTING -> SplitProgress()
            }
        }
    }
}

@Composable
private fun AlarmChoices(state: AlarmUiState, viewModel: AlarmViewModel, onHandled: () -> Unit) {
    val button: @Composable (AlarmActionOption, Modifier) -> Unit = { action, modifier ->
        OrkaActionButton(
            text = action.label,
            emphasis = action.emphasis,
            modifier = modifier,
            enabled = !state.isHandlingAction,
            onClick = {
                if (action.requiresInput) viewModel.proposeReschedule() else viewModel.handleAction(action.type, onComplete = onHandled)
            },
        )
    }
    // The primary action gets the full width; the rest pair up by weight so the choice reads as
    // one big answer and a few smaller ones instead of a column of five equals.
    val byEmphasis = state.actions.groupBy { it.emphasis }
    byEmphasis[ActionEmphasis.PRIMARY].orEmpty().forEach { button(it, Modifier) }
    (byEmphasis[ActionEmphasis.SECONDARY].orEmpty().chunked(2) + byEmphasis[ActionEmphasis.TERTIARY].orEmpty().chunked(2)).forEach { row ->
        if (row.size == 2) {
            OrkaButtonPair(first = { button(row[0], it) }, second = { button(row[1], it) })
        } else {
            button(row[0], Modifier)
        }
    }
}

@Composable
private fun RescheduleChoices(state: AlarmUiState, viewModel: AlarmViewModel, onHandled: () -> Unit) {
    val proposal = state.rescheduleProposal ?: return
    val pickTime = rememberDateTimePicker { viewModel.handleAction(InteractionType.RESCHEDULE, it, onHandled) }
    if (proposal.reason.isNotBlank()) Text(proposal.reason, style = MaterialTheme.typography.bodyLarge)
    OrkaActionButton(
        text = "Move to ${TimeFormatter.formatInstant(proposal.newDeadline)}",
        emphasis = ActionEmphasis.PRIMARY,
        enabled = !state.isHandlingAction,
        onClick = { viewModel.handleAction(InteractionType.RESCHEDULE, proposal.newDeadline, onHandled) },
    )
    OrkaActionButton(
        text = "Pick a time",
        emphasis = ActionEmphasis.SECONDARY,
        enabled = !state.isHandlingAction,
        onClick = {
            pickTime(proposal.newDeadline.atZone(ZoneId.systemDefault()))
        },
    )
    OrkaActionButton(
        text = "Back",
        emphasis = ActionEmphasis.TERTIARY,
        enabled = !state.isHandlingAction,
        onClick = viewModel::cancelReschedule,
    )
}

@Composable
private fun SplitProgress() {
    // The model is warmed up at app startup, but a cold load (e.g. the process only started to show
    // this alarm) can take minutes, and back is blocked meanwhile, so say what is going on.
    var elapsedSeconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            elapsedSeconds++
        }
    }
    Text("Splitting...", style = MaterialTheme.typography.headlineSmall)
    if (elapsedSeconds >= 5) {
        Text(
            "The first time can take a couple of minutes.",
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}
