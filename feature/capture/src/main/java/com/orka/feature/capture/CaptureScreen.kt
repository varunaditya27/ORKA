package com.orka.feature.capture

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.orka.core.common.TimeFormatter
import com.orka.core.common.UrgencyCalculator
import com.orka.core.common.displayName
import com.orka.core.designsystem.LitHeader
import com.orka.core.designsystem.OnLight
import com.orka.core.designsystem.OrkaAbyss
import com.orka.core.designsystem.OrkaActionButton
import com.orka.core.designsystem.OrkaCyan
import com.orka.core.designsystem.OrkaEmber
import com.orka.core.designsystem.OrkaFoam
import com.orka.core.designsystem.OrkaGraphite
import com.orka.core.designsystem.OrkaInk
import com.orka.core.designsystem.OrkaMist
import com.orka.core.designsystem.OrkaSpacing
import com.orka.core.designsystem.OrkaSurface
import com.orka.core.designsystem.OrkaWait
import com.orka.core.designsystem.ReminderPoint
import com.orka.core.designsystem.TaskFacts
import com.orka.core.designsystem.TimeLight
import com.orka.core.designsystem.fadingEnd
import com.orka.core.designsystem.glass
import com.orka.core.designsystem.litField
import com.orka.core.designsystem.rememberDateTimePicker
import com.orka.core.designsystem.rememberPulse
import com.orka.core.designsystem.silver
import com.orka.core.model.ActionEmphasis
import com.orka.core.model.BehaviorProfileRepository
import com.orka.core.model.ClarificationReason
import com.orka.core.model.ParserContext
import com.orka.core.model.PrimitiveType
import com.orka.core.model.ReminderEvent
import com.orka.core.model.SchedulingContext
import com.orka.core.model.Task
import com.orka.core.model.TaskClarificationAdvisor
import com.orka.core.model.TaskDraft
import com.orka.core.model.TaskDraftValidator
import com.orka.core.model.TaskParser
import com.orka.core.model.TaskRepository
import com.orka.core.model.isPreparationAndEvent
import com.orka.data.scheduler.SchedulerOrchestrator
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val MAX_INPUT_LENGTH = 500
private val IST_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
private val PREVIEW_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("EEE, d MMM 'at' h:mm a", Locale.ENGLISH)
private val DAY_TOKEN_REGEX =
    Regex("""\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""", RegexOption.IGNORE_CASE)
private val TIME_TOKEN_REGEX = Regex("""\b(\d{1,2})(?::(\d{2}))?\b""")

data class CaptureUiState(
    val input: String = "",
    val isAnalyzing: Boolean = false,
    val isConfirming: Boolean = false,
    val draft: TaskDraft? = null,
    val linkedDrafts: List<TaskDraft> = emptyList(),
    val reminderPreviews: List<List<ReminderEvent>> = emptyList(),
    val dismissedReminderKeys: Set<String> = emptySet(),
    val selectedDraftIndex: Int = 0,
    val warningMessage: String? = null,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val createdTaskId: String? = null,
    // Several separate tasks were saved: there is no single one to open.
    val savedSeveral: Boolean = false,
    val smartClarificationInstant: Instant? = null,
    val userCorrectedFields: Set<String> = emptySet(),
) {
    val drafts: List<TaskDraft> get() = linkedDrafts.ifEmpty { listOfNotNull(draft) }

    /** The first draft whose time is still unknown. */
    val openQuestion: TaskDraft? get() = drafts.firstOrNull { it.clarificationNeeded && it.clarificationReason != null }
}

@HiltViewModel
class CaptureViewModel @Inject constructor(
    private val parser: TaskParser,
    private val validator: TaskDraftValidator,
    private val taskRepository: TaskRepository,
    private val behaviorProfileRepository: BehaviorProfileRepository,
    private val schedulerOrchestrator: SchedulerOrchestrator,
    private val taskClarificationAdvisor: TaskClarificationAdvisor,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
    private val _uiState = MutableStateFlow(CaptureUiState(input = savedStateHandle[KEY_INPUT] ?: ""))
    val uiState = _uiState.asStateFlow()

    private var analyseJob: Job? = null
    private var suggestionJob: Job? = null

    /** Navigation to the new task has happened; without this it would repeat on every return here. */
    fun onCreatedTaskOpened() {
        _uiState.value = _uiState.value.copy(createdTaskId = null)
    }

    fun updateInput(rawInput: String) {
        // Bounds what actually reaches the Gemma prompt — a pasted email/document rather than a
        // typed task description would otherwise go in unbounded, degrading a small on-device
        // model's output quality and pushing inference closer to GEMMA_INFERENCE_TIMEOUT_MS.
        // 500 chars is generous for a task description while still rejecting accidental pastes.
        val input = rawInput.take(MAX_INPUT_LENGTH)
        savedStateHandle[KEY_INPUT] = input
        // A result for text that has since changed must not land on top of the new text.
        analyseJob?.cancel()
        suggestionJob?.cancel()
        _uiState.value = _uiState.value.copy(
            input = input,
            isAnalyzing = false,
            draft = null,
            linkedDrafts = emptyList(),
            reminderPreviews = emptyList(),
            dismissedReminderKeys = emptySet(),
            selectedDraftIndex = 0,
            warningMessage = null,
            errorMessage = null,
            infoMessage = null,
            createdTaskId = null,
            smartClarificationInstant = null,
            userCorrectedFields = emptySet(),
        )
    }

    /** Back to the text while it is still being read. */
    fun stopReading() {
        analyseJob?.cancel()
        _uiState.value = _uiState.value.copy(isAnalyzing = false)
    }

    /** Takes the plain reading, which needs no model, over a better one later. */
    fun readWithoutWaiting() = analyse(quickly = true)

    fun analyse(quickly: Boolean = false) {
        val input = _uiState.value.input.trim()
        if (input.isBlank()) {
            _uiState.value = _uiState.value.copy(
                warningMessage = null,
                infoMessage = null,
                errorMessage = "Describe the task first.",
            )
            return
        }
        analyseJob?.cancel()
        analyseJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                isAnalyzing = true,
                warningMessage = null,
                errorMessage = null,
                infoMessage = null,
            )
            val result = try {
                if (quickly) parser.parseQuickly(input, ParserContext()) else parser.parse(input, ParserContext())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                _uiState.value = _uiState.value.copy(
                    isAnalyzing = false,
                    errorMessage = "Couldn't read that. Try rephrasing it, for example \"Submit report by Friday 5pm\".",
                )
                return@launch
            }
            val previews = buildReminderPreviews(result.linkedDrafts)
            _uiState.value = _uiState.value.copy(
                isAnalyzing = false,
                draft = result.draft,
                linkedDrafts = result.linkedDrafts,
                reminderPreviews = previews,
                dismissedReminderKeys = emptySet(),
                selectedDraftIndex = 0,
                warningMessage = result.issues.firstOrNull(),
                errorMessage = null,
                infoMessage = null,
                smartClarificationInstant = null,
                userCorrectedFields = emptySet(),
            )

            suggestTimeForOpenQuestion()
        }
    }

    /**
     * Never blocks showing the question: the fixed answers are there at once, and one that fits the
     * task joins them if the model has it in time.
     */
    private fun suggestTimeForOpenQuestion() {
        suggestionJob?.cancel()
        val draft = _uiState.value.openQuestion ?: return
        if (draft.clarificationReason != ClarificationReason.NO_DEADLINE_DETECTED &&
            draft.clarificationReason != ClarificationReason.VAGUE_TEMPORAL_EXPRESSION
        ) {
            return
        }
        suggestionJob = viewModelScope.launch {
            val suggestion = try {
                taskClarificationAdvisor.suggestDeadline(draft)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            // Only while that question is still the one on screen.
            if (suggestion != null && _uiState.value.openQuestion == draft) {
                _uiState.value = _uiState.value.copy(smartClarificationInstant = suggestion)
            }
        }
    }

    fun dismissDraft() {
        suggestionJob?.cancel()
        _uiState.value = _uiState.value.copy(
            draft = null,
            linkedDrafts = emptyList(),
            reminderPreviews = emptyList(),
            dismissedReminderKeys = emptySet(),
            selectedDraftIndex = 0,
            warningMessage = null,
            errorMessage = null,
            infoMessage = null,
            smartClarificationInstant = null,
        )
    }

    fun selectDraft(index: Int) {
        val current = _uiState.value
        val drafts = current.drafts
        if (drafts.isEmpty()) return
        _uiState.value = current.copy(selectedDraftIndex = index.coerceIn(0, drafts.lastIndex))
    }

    fun toggleReminderSuppression(draftIndex: Int, reminder: ReminderEvent) {
        val current = _uiState.value
        val key = reminderPreviewKey(draftIndex, reminder)
        val updatedKeys = current.dismissedReminderKeys.toMutableSet()
        if (!updatedKeys.add(key)) updatedKeys.remove(key)
        _uiState.value = current.copy(dismissedReminderKeys = updatedKeys)
    }

    fun applyClarification(resolvedInstant: Instant) {
        viewModelScope.launch {
            val current = _uiState.value
            val drafts = current.drafts
            val question = current.openQuestion ?: return@launch

            if (resolvedInstant.isBefore(Instant.now().minusSeconds(30))) {
                _uiState.value = current.copy(errorMessage = "Pick a future date/time to continue.")
                return@launch
            }

            // Preparation and its event share the answer. Separate things only have their own.
            val isShared = drafts.isPreparationAndEvent()
            val updated = drafts.map { draft ->
                if (!isShared && draft !== question) return@map draft
                val shouldAnchorEvent = draft.primitiveType != PrimitiveType.TASK
                draft.copy(
                    deadline = resolvedInstant,
                    deadlineConfidence = maxOf(draft.deadlineConfidence, 0.95f),
                    eventStartTime = if (shouldAnchorEvent) resolvedInstant else null,
                    clarificationNeeded = false,
                    clarificationReason = null,
                    lowConfidenceFields = draft.lowConfidenceFields - "deadline",
                    urgencyScore = UrgencyCalculator.urgencyScore(resolvedInstant, Instant.now(), draft.estimatedEffortMinutes),
                )
            }

            val previews = buildReminderPreviews(updated)
            _uiState.value = current.copy(
                draft = updated.first(),
                linkedDrafts = updated,
                reminderPreviews = previews,
                dismissedReminderKeys = emptySet(),
                warningMessage = null,
                errorMessage = null,
                selectedDraftIndex = current.selectedDraftIndex.coerceIn(0, updated.lastIndex),
                smartClarificationInstant = null,
                userCorrectedFields = current.userCorrectedFields + "deadline",
            )
            suggestTimeForOpenQuestion()
        }
    }

    fun confirmDraft() {
        val currentState = _uiState.value
        // Without this, a rapid double-tap would re-enter this function while the first
        // confirmDraft() coroutine is still mid-flight and create a second, duplicate task
        // (each call builds a fresh Task with a new random id) with its own duplicate reminders.
        if (currentState.isConfirming) return
        val drafts = currentState.drafts
        if (drafts.isEmpty()) return

        val firstInvalid = drafts
            .map { it to validator.validate(it) }
            .firstOrNull { (_, validation) -> !validation.isValid }

        if (firstInvalid != null) {
            val (_, validation) = firstInvalid
            _uiState.value = _uiState.value.copy(
                warningMessage = null,
                infoMessage = null,
                errorMessage = validation.errors.firstOrNull() ?: "Review the task details.",
            )
            return
        }

        val now = Instant.now()
        if (drafts.any { it.deadline?.isAfter(now) == false }) {
            _uiState.value = _uiState.value.copy(
                warningMessage = null,
                infoMessage = null,
                errorMessage = "That time has passed while this was open. Re-enter the task with a new time.",
            )
            return
        }

        _uiState.value = _uiState.value.copy(isConfirming = true)

        viewModelScope.launch {
            try {
                save(drafts, currentState, now)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                _uiState.value = _uiState.value.copy(isConfirming = false, errorMessage = "Couldn\u2019t save. Try again.")
            }
        }
    }

    private suspend fun save(drafts: List<TaskDraft>, currentState: CaptureUiState, now: Instant) {
        val profile = behaviorProfileRepository.getProfile()
        val createdTasks = mutableListOf<Task>()

        drafts.forEachIndexed { index, draft ->
            val deadline = draft.deadline ?: return@forEachIndexed
            val task = Task(
                rawInput = draft.rawInput,
                title = draft.title,
                description = draft.description,
                deadline = deadline,
                deadlineConfidence = draft.deadlineConfidence,
                primitiveType = draft.primitiveType,
                eventStartTime = draft.eventStartTime,
                eventDurationMinutes = draft.eventDurationMinutes,
                preEventProfile = draft.preEventProfile,
                linkedEntityId = draft.linkedEntityId,
                clarificationNeeded = draft.clarificationNeeded,
                clarificationReason = draft.clarificationReason,
                resolvedTimezone = draft.resolvedTimezone,
                temporalExpressionRaw = draft.temporalExpressionRaw,
                category = draft.category,
                estimatedEffortMinutes = draft.estimatedEffortMinutes,
                urgencyScore = draft.urgencyScore,
                createdAt = now,
                updatedAt = now,
                userCorrectedFields = currentState.userCorrectedFields,
            )
            val savedTask = taskRepository.upsertTask(task)
            createdTasks += savedTask

            // Save exactly what was previewed. Rebuilding the schedule here would shift every
            // "from now" reminder by the seconds spent reading the preview, so the ones the
            // user removed would no longer be recognized and would quietly come back.
            val previewed = currentState.reminderPreviews.getOrNull(index).orEmpty()
            val kept = previewed.filterNot { reminderPreviewKey(index, it) in currentState.dismissedReminderKeys }
            val stillAhead = kept.filter { it.scheduledTime.isAfter(now) }
            val reminders = if (stillAhead.isEmpty() && (previewed.isEmpty() || kept.isNotEmpty())) {
                // The preview went stale while the screen sat open (or never existed).
                schedulerOrchestrator.schedule(
                    task = savedTask,
                    context = SchedulingContext(profile = profile, interactionHistory = emptyList(), now = now),
                ).second
            } else {
                stillAhead.map { it.copy(taskId = savedTask.id) }
            }
            schedulerOrchestrator.persistSchedule(savedTask.id, reminders)
        }

        savedStateHandle[KEY_INPUT] = ""
        _uiState.value = if (createdTasks.size == 1 || drafts.isPreparationAndEvent()) {
            CaptureUiState(createdTaskId = createdTasks.firstOrNull()?.id)
        } else {
            CaptureUiState(savedSeveral = true)
        }
    }

    private suspend fun buildReminderPreviews(drafts: List<TaskDraft>): List<List<ReminderEvent>> {
        val profile = behaviorProfileRepository.getProfile()
        val now = Instant.now()
        return drafts.map { draft ->
            // A draft that still needs clarification may carry a time that has passed.
            if (draft.clarificationNeeded) return@map emptyList()
            val previewTask = draft.toTask(now) ?: return@map emptyList()
            runCatching {
                schedulerOrchestrator.schedule(
                    task = previewTask,
                    context = SchedulingContext(
                        profile = profile,
                        interactionHistory = emptyList(),
                        now = now,
                    ),
                ).second
            }.getOrElse { emptyList() }
        }
    }

    private companion object {
        const val KEY_INPUT = "capture_input"
    }
}

private fun TaskDraft.toTask(now: Instant): Task? {
    val resolvedDeadline = deadline ?: return null
    return Task(
        rawInput = rawInput,
        title = title.ifBlank { "Untitled task" },
        description = description,
        deadline = resolvedDeadline,
        deadlineConfidence = deadlineConfidence,
        primitiveType = primitiveType,
        eventStartTime = eventStartTime,
        eventDurationMinutes = eventDurationMinutes,
        preEventProfile = preEventProfile,
        linkedEntityId = linkedEntityId,
        clarificationNeeded = clarificationNeeded,
        clarificationReason = clarificationReason,
        resolvedTimezone = resolvedTimezone,
        temporalExpressionRaw = temporalExpressionRaw,
        category = category,
        estimatedEffortMinutes = estimatedEffortMinutes,
        urgencyScore = urgencyScore,
        createdAt = now,
        updatedAt = now,
    )
}

private fun reminderPreviewKey(draftIndex: Int, reminder: ReminderEvent): String {
    val minuteBucket = reminder.scheduledTime.epochSecond / 60
    return "$draftIndex|${reminder.minutesBeforeAnchor ?: Long.MIN_VALUE}|${reminder.reminderLabel ?: ""}|$minuteBucket"
}

private fun toFutureOrTomorrow(candidate: ZonedDateTime, now: ZonedDateTime): ZonedDateTime {
    return if (candidate.isAfter(now)) candidate else candidate.plusDays(1)
}

private fun parseDayOfWeek(rawInput: String): DayOfWeek? {
    val token = DAY_TOKEN_REGEX.find(rawInput)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
    return when (token) {
        "monday" -> DayOfWeek.MONDAY
        "tuesday" -> DayOfWeek.TUESDAY
        "wednesday" -> DayOfWeek.WEDNESDAY
        "thursday" -> DayOfWeek.THURSDAY
        "friday" -> DayOfWeek.FRIDAY
        "saturday" -> DayOfWeek.SATURDAY
        "sunday" -> DayOfWeek.SUNDAY
        else -> null
    }
}

private fun parseHourMinute(rawInput: String): Pair<Int, Int>? {
    val match = TIME_TOKEN_REGEX.find(rawInput) ?: return null
    val hour = match.groupValues[1].toIntOrNull()?.coerceIn(1, 12) ?: return null
    val minute = match.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
    return hour to minute
}

private fun clarificationQuestion(reason: ClarificationReason, draft: TaskDraft): String = when (reason) {
    ClarificationReason.NO_DEADLINE_DETECTED -> "By when?"
    ClarificationReason.VAGUE_TEMPORAL_EXPRESSION -> "When exactly?"
    ClarificationReason.AMBIGUOUS_DAY_REFERENCE -> "Which day?"
    ClarificationReason.MORNING_PASSED -> "This ${draft.temporalExpressionRaw ?: "morning"} is over. When instead?"
    ClarificationReason.AMBIGUOUS_AM_PM -> "Morning or evening?"
    ClarificationReason.DATE_IN_PAST -> "That time has passed. When instead?"
}

/** Each answer is lit as far as it would light the task. */
@Composable
private fun ClarificationChoiceCard(
    title: String,
    at: Instant,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    val left = remember(at) { Duration.between(Instant.now(), at) }
    OnLight {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(OrkaAbyss)
                .litField(TimeLight.fill(left), TimeLight.at(left))
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = OrkaSpacing.md),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClarificationSheet(
    reason: ClarificationReason,
    draft: TaskDraft,
    smartSuggestion: Instant?,
    showTitle: Boolean,
    onApply: (Instant) -> Unit,
    onCancel: () -> Unit,
) {
    val pickTime = rememberDateTimePicker(onApply)
    val nowIst = ZonedDateTime.now(IST_ZONE)
    val fallbackReference = draft.deadline?.atZone(IST_ZONE) ?: nowIst.with(LocalTime.of(9, 0))

    // Always dismissable, back to editing the text: swiping hides the sheet whatever the callback
    // does, so ignoring it left an invisible sheet that swallowed every touch.
    ModalBottomSheet(
        onDismissRequest = onCancel,
        // Half open, a short screen would hide most of the answers.
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.Transparent,
        contentColor = OrkaFoam,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF262B3A), OrkaGraphite, OrkaAbyss)))
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = OrkaSpacing.edge)
                .padding(top = 28.dp, bottom = OrkaSpacing.md),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column {
                Text(
                    text = clarificationQuestion(reason, draft),
                    style = MaterialTheme.typography.headlineLarge,
                    modifier = Modifier.semantics { heading() },
                )
                if (showTitle) Text(draft.title, style = MaterialTheme.typography.titleLarge, color = OrkaMist)
            }

            when (reason) {
                ClarificationReason.NO_DEADLINE_DETECTED,
                ClarificationReason.VAGUE_TEMPORAL_EXPRESSION,
                -> {
                    smartSuggestion?.let { suggested ->
                        ClarificationChoiceCard(
                            at = suggested,
                            title = suggested.atZone(IST_ZONE).format(PREVIEW_TIME_FORMATTER),
                            subtitle = "Suggested",
                        ) {
                            onApply(suggested)
                        }
                    }

                    // Left out once 6 PM has gone, rather than meaning tomorrow while saying today.
                    val thisEvening = nowIst.with(LocalTime.of(18, 0))
                    if (thisEvening.isAfter(nowIst.plusMinutes(10))) {
                        ClarificationChoiceCard(
                            at = thisEvening.toInstant(),
                            title = "Today at 6:00 PM",
                        ) {
                            onApply(thisEvening.toInstant())
                        }
                    }

                    ClarificationChoiceCard(
                        at = nowIst.plusDays(1).with(LocalTime.of(9, 0)).toInstant(),
                        title = "Tomorrow at 9:00 AM",
                    ) {
                        onApply(nowIst.plusDays(1).with(LocalTime.of(9, 0)).toInstant())
                    }

                    val weekEnd = nowIst
                        .with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
                        .with(LocalTime.of(23, 59))
                        .let { if (it.isAfter(nowIst)) it else it.plusWeeks(1) }

                    ClarificationChoiceCard(
                        at = weekEnd.toInstant(),
                        title = "End of this week",
                        subtitle = weekEnd.format(PREVIEW_TIME_FORMATTER),
                    ) {
                        onApply(weekEnd.toInstant())
                    }

                    OrkaActionButton(
                        text = "Pick a time",
                        emphasis = ActionEmphasis.SECONDARY,
                    ) {
                        pickTime(fallbackReference)
                    }
                }

                ClarificationReason.MORNING_PASSED -> {
                    val afternoon = toFutureOrTomorrow(nowIst.with(LocalTime.of(14, 0)), nowIst)
                    ClarificationChoiceCard(
                        at = afternoon.toInstant(),
                        title = if (afternoon.toLocalDate() == nowIst.toLocalDate()) "This afternoon" else "Tomorrow afternoon",
                        subtitle = afternoon.format(PREVIEW_TIME_FORMATTER),
                    ) {
                        onApply(afternoon.toInstant())
                    }

                    ClarificationChoiceCard(
                        at = nowIst.plusDays(1).with(LocalTime.of(9, 0)).toInstant(),
                        title = "Tomorrow morning",
                        subtitle = nowIst.plusDays(1).with(LocalTime.of(9, 0)).format(PREVIEW_TIME_FORMATTER),
                    ) {
                        onApply(nowIst.plusDays(1).with(LocalTime.of(9, 0)).toInstant())
                    }

                    OrkaActionButton(
                        text = "Pick a time",
                        emphasis = ActionEmphasis.SECONDARY,
                    ) {
                        pickTime(fallbackReference)
                    }
                }

                ClarificationReason.AMBIGUOUS_DAY_REFERENCE -> {
                    val targetDay = parseDayOfWeek(draft.rawInput) ?: DayOfWeek.FRIDAY
                    val baseTime = draft.deadline?.atZone(IST_ZONE)?.toLocalTime() ?: LocalTime.of(9, 0)
                    val firstCandidate = ZonedDateTime.of(
                        nowIst.toLocalDate().with(TemporalAdjusters.next(targetDay)),
                        baseTime,
                        IST_ZONE,
                    )
                    val secondCandidate = firstCandidate.plusWeeks(1)

                    ClarificationChoiceCard(
                        at = firstCandidate.toInstant(),
                        title = firstCandidate.format(DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH)),
                        subtitle = firstCandidate.format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)),
                    ) {
                        onApply(firstCandidate.toInstant())
                    }

                    ClarificationChoiceCard(
                        at = secondCandidate.toInstant(),
                        title = secondCandidate.format(DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH)),
                        subtitle = secondCandidate.format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)),
                    ) {
                        onApply(secondCandidate.toInstant())
                    }

                    OrkaActionButton(
                        text = "Pick a time",
                        emphasis = ActionEmphasis.SECONDARY,
                    ) {
                        pickTime(firstCandidate)
                    }
                }

                ClarificationReason.AMBIGUOUS_AM_PM -> {
                    val (hour12, minute) = parseHourMinute(draft.temporalExpressionRaw ?: draft.rawInput) ?: (9 to 0)
                    val baseDate = draft.deadline?.atZone(IST_ZONE)?.toLocalDate() ?: nowIst.toLocalDate()
                    var amCandidate = ZonedDateTime.of(
                        baseDate,
                        LocalTime.of(if (hour12 == 12) 0 else hour12, minute),
                        IST_ZONE,
                    )
                    var pmCandidate = ZonedDateTime.of(
                        baseDate,
                        LocalTime.of(if (hour12 == 12) 12 else hour12 + 12, minute),
                        IST_ZONE,
                    )
                    if (amCandidate.isBefore(nowIst.minusMinutes(1))) amCandidate = amCandidate.plusDays(1)
                    if (pmCandidate.isBefore(nowIst.minusMinutes(1))) pmCandidate = pmCandidate.plusDays(1)

                    ClarificationChoiceCard(
                        at = amCandidate.toInstant(),
                        title = "AM (${String.format(Locale.ENGLISH, "%02d:%02d", hour12, minute)})",
                        subtitle = amCandidate.format(PREVIEW_TIME_FORMATTER),
                    ) {
                        onApply(amCandidate.toInstant())
                    }

                    ClarificationChoiceCard(
                        at = pmCandidate.toInstant(),
                        title = "PM (${String.format(Locale.ENGLISH, "%02d:%02d", hour12, minute)})",
                        subtitle = pmCandidate.format(PREVIEW_TIME_FORMATTER),
                    ) {
                        onApply(pmCandidate.toInstant())
                    }

                    OrkaActionButton(
                        text = "Pick a time",
                        emphasis = ActionEmphasis.SECONDARY,
                    ) {
                        pickTime(pmCandidate)
                    }
                }

                ClarificationReason.DATE_IN_PAST -> {
                    // The same time of day on the next day it is still ahead, however old the date was.
                    val tomorrow = toFutureOrTomorrow(nowIst.with(fallbackReference.toLocalTime()), nowIst)
                    ClarificationChoiceCard(
                        at = tomorrow.toInstant(),
                        title = if (tomorrow.toLocalDate() == nowIst.toLocalDate()) "Today (same time)" else "Tomorrow (same time)",
                        subtitle = tomorrow.format(PREVIEW_TIME_FORMATTER),
                    ) {
                        onApply(tomorrow.toInstant())
                    }

                    OrkaActionButton(
                        text = "Pick a different date",
                        emphasis = ActionEmphasis.SECONDARY,
                    ) {
                        pickTime(tomorrow)
                    }
                }
            }

            OrkaActionButton(
                text = "Back",
                emphasis = ActionEmphasis.TERTIARY,
                onClick = onCancel,
            )
        }
    }
}

@Composable
fun CaptureRoute(
    modifier: Modifier = Modifier,
    onClose: () -> Unit,
    onTaskCreated: (String) -> Unit,
    viewModel: CaptureViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(state.createdTaskId) {
        state.createdTaskId?.let { taskId ->
            viewModel.onCreatedTaskOpened()
            onTaskCreated(taskId)
        }
    }

    LaunchedEffect(state.savedSeveral) { if (state.savedSeveral) onClose() }

    val drafts = state.drafts
    val question = state.openQuestion
    val reason = question?.clarificationReason
    val confirming = drafts.isNotEmpty() && question == null

    if (question != null && reason != null) {
        ClarificationSheet(
            reason = reason,
            draft = question,
            smartSuggestion = state.smartClarificationInstant,
            showTitle = drafts.size > 1 && !drafts.isPreparationAndEvent(),
            onApply = viewModel::applyClarification,
            onCancel = viewModel::dismissDraft,
        )
    }

    // Back from the summary returns to the text, not out of the screen with the text lost.
    BackHandler(enabled = confirming && !state.isConfirming, onBack = viewModel::dismissDraft)
    BackHandler(enabled = state.isAnalyzing, onBack = viewModel::stopReading)

    OrkaSurface(modifier) {
        AnimatedContent(
            targetState = confirming,
            transitionSpec = {
                val direction = if (targetState) 1 else -1
                (fadeIn(tween(260, 90)) + slideInVertically(tween(320)) { direction * it / 10 }) togetherWith fadeOut(tween(90))
            },
            label = "capture step",
        ) { showConfirmation ->
            if (showConfirmation) Confirmation(state, drafts, viewModel) else Composer(state, viewModel, onClose)
        }
    }
}

private val EXAMPLES = listOf(
    "Submit the DBMS lab by Friday 5pm",
    "Study for the OS exam on Monday at 10am",
    "Call the bank tomorrow morning",
)

@Composable
private fun Composer(state: CaptureUiState, viewModel: CaptureViewModel, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // Opening the screen is already the decision to type. Coming back to edit is not: the text is
    // there to be read first.
    LaunchedEffect(Unit) { if (state.input.isEmpty()) focus.requestFocus() }
    LaunchedEffect(state.isAnalyzing) { if (state.isAnalyzing) keyboard?.hide() }

    AnimatedVisibility(state.isAnalyzing, enter = fadeIn(tween(400)), exit = fadeOut(tween(200))) { ReadingLight() }
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = OrkaSpacing.edge),
    ) {
        Spacer(Modifier.height(OrkaSpacing.sm))
        IconButton(onClick = onClose, modifier = Modifier.offset(x = (-12).dp)) {
            Icon(Icons.Outlined.Close, contentDescription = "Close", modifier = Modifier.size(28.dp))
        }
        val scroll = rememberScrollState()
        Column(
            Modifier
                .weight(1f)
                .fadingEnd(scroll)
                .verticalScroll(scroll)
                .padding(top = OrkaSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OrkaSpacing.md),
        ) {
            // A sentence is written large; a pasted paragraph steps down so that more of it can be seen.
            val style = if (state.input.length > 90) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.displaySmall
            BasicTextField(
                value = state.input,
                onValueChange = viewModel::updateInput,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 96.dp)
                    .focusRequester(focus)
                    .semantics { contentDescription = "What needs to be done?" },
                textStyle = style.copy(color = OrkaFoam),
                cursorBrush = SolidColor(OrkaCyan),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                decorationBox = { field ->
                    if (state.input.isEmpty()) {
                        Text("What needs to be done, and by when?", style = MaterialTheme.typography.displaySmall, color = OrkaMist)
                    }
                    field()
                },
            )
            // Only worth knowing when it is about to matter.
            if (state.input.length > MAX_INPUT_LENGTH - 100) {
                Text("${MAX_INPUT_LENGTH - state.input.length} characters left", style = MaterialTheme.typography.bodyMedium, color = OrkaMist)
            }
            state.errorMessage?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = OrkaEmber) }
            state.infoMessage?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = OrkaCyan) }

            AnimatedVisibility(state.input.isEmpty(), enter = fadeIn(), exit = fadeOut(tween(90))) {
                Column {
                    EXAMPLES.forEach { example ->
                        Text(
                            example,
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button) { viewModel.updateInput(example) }
                                .padding(vertical = 13.dp),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
        }
        if (state.isAnalyzing) {
            OnLight { OrkaWait("Reading...", viewModel::readWithoutWaiting, Modifier.padding(vertical = OrkaSpacing.md)) }
        } else {
            OrkaActionButton(
                text = "Next",
                emphasis = ActionEmphasis.PRIMARY,
                modifier = Modifier.padding(vertical = OrkaSpacing.md),
                enabled = state.input.isNotBlank(),
                onClick = { viewModel.analyse() },
            )
        }
    }
}

/** Looking for the deadline: the light has no place to stand yet. Runs only while it is shown. */
@Composable
private fun ReadingLight() {
    val edge = rememberPulse(0.12f, 0.9f, 2_400)
    Box(Modifier.fillMaxSize().litField({ edge.value }, TimeLight.at(Duration.ofDays(2))))
}

@Composable
private fun Confirmation(state: CaptureUiState, drafts: List<TaskDraft>, viewModel: CaptureViewModel) {
    // Still composed while it animates out after saving, when there is no draft left to show.
    val index = state.selectedDraftIndex.coerceIn(0, drafts.lastIndex.coerceAtLeast(0))
    val draft = drafts.getOrNull(index) ?: return
    val reminders = state.reminderPreviews.getOrNull(index).orEmpty()
    val haptics = LocalHapticFeedback.current

    Column(
        Modifier
            .fillMaxSize()
            .background(OrkaAbyss),
    ) {
        val scroll = rememberScrollState()
        Column(
            Modifier
                .weight(1f)
                .fadingEnd(scroll)
                .verticalScroll(scroll),
        ) {
            val at = if (draft.primitiveType == PrimitiveType.TASK) draft.deadline else draft.eventStartTime ?: draft.deadline
            val now = remember(draft) { Instant.now() }
            val left = Duration.between(now, at ?: now)
            LitHeader(TimeLight.fill(left), TimeLight.at(left)) {
                Column(Modifier.padding(horizontal = OrkaSpacing.edge).padding(top = OrkaSpacing.lg)) {
                    if (drafts.size > 1) {
                        DraftSwitch(drafts, index, viewModel::selectDraft)
                        Spacer(Modifier.height(OrkaSpacing.lg))
                    }
                    Text(draft.title, style = MaterialTheme.typography.headlineLarge)
                    Spacer(Modifier.height(OrkaSpacing.md))
                    at?.let {
                        Text(TimeFormatter.formatDay(it), style = silver(MaterialTheme.typography.displayMedium))
                        Text(
                            (if (draft.primitiveType == PrimitiveType.TASK) "due at " else "starts at ") + TimeFormatter.formatTime(it),
                            style = MaterialTheme.typography.headlineMedium,
                        )
                    }
                    if ("deadline" in draft.lowConfidenceFields) {
                        Spacer(Modifier.height(OrkaSpacing.md))
                        Row(horizontalArrangement = Arrangement.spacedBy(OrkaSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Visibility, contentDescription = null, modifier = Modifier.size(20.dp))
                            Text("Is this time right?", style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }

            TaskFacts(
                draft.category,
                draft.estimatedEffortMinutes,
                Modifier.padding(horizontal = OrkaSpacing.edge, vertical = OrkaSpacing.sm),
                kind = (draft.preEventProfile?.displayName() ?: "Meeting").takeIf { draft.primitiveType != PrimitiveType.TASK },
            )

            if (reminders.isNotEmpty()) {
                Column(Modifier.padding(horizontal = OrkaSpacing.edge).padding(top = OrkaSpacing.md, bottom = OrkaSpacing.sm)) {
                    Text("Reminders", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                }
                reminders.forEachIndexed { position, reminder ->
                    val kept = reminderPreviewKey(index, reminder) !in state.dismissedReminderKeys
                    ReminderPoint(
                        title = TimeFormatter.formatInstant(reminder.scheduledTime),
                        detail = reminder.minutesBeforeAnchor
                            ?.let { "${TimeFormatter.humanizeDuration(Duration.ofMinutes(it))} before" },
                        isFirst = position == 0,
                        isLast = position == reminders.lastIndex,
                        modifier = Modifier.padding(horizontal = OrkaSpacing.md),
                        enabled = kept,
                        color = at?.let { TimeLight.at(Duration.between(reminder.scheduledTime, it).abs()).edge } ?: OrkaCyan,
                        onToggle = {
                            haptics.performHapticFeedback(if (kept) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                            viewModel.toggleReminderSuppression(index, reminder)
                        },
                    )
                }
            }
            Spacer(Modifier.height(OrkaSpacing.md))
        }

        Column(Modifier.navigationBarsPadding().padding(horizontal = OrkaSpacing.edge).padding(top = OrkaSpacing.sm, bottom = OrkaSpacing.sm)) {
            state.errorMessage?.let {
                Text(it, Modifier.padding(bottom = OrkaSpacing.sm), style = MaterialTheme.typography.bodyLarge, color = OrkaEmber)
            }
            OrkaActionButton(
                text = when {
                    state.isConfirming -> "Saving..."
                    drafts.size > 2 -> "Save all ${drafts.size}"
                    drafts.size == 2 -> "Save both"
                    else -> "Save task"
                },
                emphasis = ActionEmphasis.PRIMARY,
                enabled = !state.isConfirming,
                onClick = viewModel::confirmDraft,
            )
            OrkaActionButton(
                text = "Edit",
                emphasis = ActionEmphasis.TERTIARY,
                enabled = !state.isConfirming,
                onClick = viewModel::dismissDraft,
            )
        }
    }
}

/** Drafts from one sentence are saved together but read one at a time. */
@Composable
private fun DraftSwitch(drafts: List<TaskDraft>, selected: Int, onSelect: (Int) -> Unit) {
    val arePair = drafts.isPreparationAndEvent()
    Row(
        Modifier
            .glass(RoundedCornerShape(24.dp))
            .padding(4.dp)
            .selectableGroup(),
    ) {
        drafts.forEachIndexed { index, draft ->
            val isSelected = index == selected
            val fill by animateColorAsState(if (isSelected) OrkaFoam else Color.Transparent, label = "segment")
            Text(
                // Separate things are told apart by the title right below.
                if (arePair) (if (draft.primitiveType == PrimitiveType.EVENT) "Event" else "Prep task") else "${index + 1}",
                Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(fill)
                    .selectable(isSelected, role = Role.Tab) { onSelect(index) }
                    .padding(horizontal = 18.dp, vertical = 14.dp)
                    .then(if (arePair) Modifier else Modifier.semantics { contentDescription = draft.title }),
                style = MaterialTheme.typography.titleSmall,
                color = if (isSelected) OrkaInk else OrkaFoam,
            )
        }
    }
}
