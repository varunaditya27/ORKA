package com.orka.core.model

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

enum class TaskCategory {
    ACADEMIC,
    PERSONAL,
    PROFESSIONAL,
    CLUB,
    HEALTH,
    FINANCIAL,
    OTHER,
}

enum class TaskStatus {
    PENDING,
    ACTIVE,
    SNOOZED,
    COMPLETED,
    OVERDUE,
    DISMISSED,
}

enum class ReminderStatus {
    SCHEDULED,
    FIRED,
    CANCELLED,
    MISSED,
}

enum class InteractionType {
    START_TASK,
    SNOOZE_SHORT,
    SNOOZE_LONG,
    SNOOZE_CUSTOM,
    MARK_DONE,
    RESCHEDULE,
    SPLIT_TASK,
    ACKNOWLEDGE,
    IGNORE,
    DISMISS_TASK,
}

enum class SchedulerMode {
    RULE_BASED,
    ADAPTIVE,
    RL,
}

enum class AlarmCapabilityState {
    READY,
    EXACT_ALARM_DENIED,
    NOTIFICATION_BLOCKED,
    ALARM_CHANNEL_BLOCKED,
    FULL_SCREEN_INTENT_DENIED,
    BATTERY_OPTIMIZATION_ENABLED,
    OEM_ACTION_REQUIRED,
}

/**
 * Per-check breakdown backing [AlarmCapabilityState]. [AlarmCapabilityState] collapses these
 * into a single "worst" value for warnings/summaries; UI that needs to show every check's own
 * status independently (e.g. onboarding, where a user might need to grant several permissions
 * in any order) should read this instead.
 */
data class AlarmCapabilities(
    val exactAlarmsGranted: Boolean = false,
    val notificationsGranted: Boolean = false,
    // Independent of notificationsGranted (the app-level toggle) — Android lets a user mute or
    // downgrade a single notification channel while leaving the app's notifications on overall.
    // A user who finds ORKA's alarm channel too disruptive and quiets just that channel would
    // otherwise pass every other check while reminders silently stop showing meaningfully.
    val alarmChannelEnabled: Boolean = true,
    // Enforced by the platform only on API 34+ (Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT);
    // defaults true so pre-34 devices — where this restriction doesn't exist — never show it as failing.
    val fullScreenIntentGranted: Boolean = true,
    val batteryOptimizationIgnored: Boolean = false,
    val oemActionNeeded: Boolean = false,
) {
    /** Nothing Android can report on is keeping an alarm from ringing on time, on screen. */
    val allGranted: Boolean
        get() = exactAlarmsGranted && notificationsGranted && alarmChannelEnabled && fullScreenIntentGranted && batteryOptimizationIgnored
}

enum class ParseMode {
    GEMMA,
    FALLBACK,
    ERROR,
}

enum class PrimitiveType {
    EVENT,
    TASK,
    DERIVED_TASK_EVENT,
}

enum class PreEventProfile {
    MEETING,
    EXAM,
    APPOINTMENT,
    TRAVEL,
    CALL,
    DEADLINE_EVENT,
}

enum class ClarificationReason {
    NO_DEADLINE_DETECTED,
    VAGUE_TEMPORAL_EXPRESSION,
    AMBIGUOUS_DAY_REFERENCE,
    MORNING_PASSED,
    AMBIGUOUS_AM_PM,
    DATE_IN_PAST,
}

enum class ActionEmphasis {
    PRIMARY,
    SECONDARY,
    TERTIARY,
}

data class Task(
    val id: String = UUID.randomUUID().toString(),
    val rawInput: String,
    val title: String,
    val description: String? = null,
    val deadline: Instant,
    val deadlineConfidence: Float,
    val primitiveType: PrimitiveType = PrimitiveType.TASK,
    val eventStartTime: Instant? = null,
    val eventDurationMinutes: Int? = null,
    val preEventProfile: PreEventProfile? = null,
    val linkedEntityId: String? = null,
    val clarificationNeeded: Boolean = false,
    val clarificationReason: ClarificationReason? = null,
    val resolvedTimezone: String = "Asia/Kolkata",
    val temporalExpressionRaw: String? = null,
    val category: TaskCategory,
    val estimatedEffortMinutes: Int,
    val urgencyScore: Float,
    val status: TaskStatus = TaskStatus.PENDING,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = Instant.now(),
    val completedAt: Instant? = null,
    val userCorrectedFields: Set<String> = emptySet(),
)

data class TaskDraft(
    val rawInput: String,
    val title: String = "",
    val description: String? = null,
    val deadline: Instant? = null,
    val deadlineConfidence: Float = 0f,
    val primitiveType: PrimitiveType = PrimitiveType.TASK,
    val eventStartTime: Instant? = null,
    val eventDurationMinutes: Int? = null,
    val preEventProfile: PreEventProfile? = null,
    val linkedEntityId: String? = null,
    val clarificationNeeded: Boolean = false,
    val clarificationReason: ClarificationReason? = null,
    val resolvedTimezone: String = "Asia/Kolkata",
    val temporalExpressionRaw: String? = null,
    val category: TaskCategory = TaskCategory.OTHER,
    val estimatedEffortMinutes: Int = 30,
    val urgencyScore: Float = 1f,
    val lowConfidenceFields: Set<String> = emptySet(),
    val parseMode: ParseMode = ParseMode.FALLBACK,
)

/**
 * Work and the event it prepares for, as opposed to separate things that happened to be said in one
 * sentence. The pair shares one moment; the others each have their own.
 */
fun List<TaskDraft>.isPreparationAndEvent(): Boolean =
    size == 2 && this[0].primitiveType == PrimitiveType.TASK && this[1].primitiveType == PrimitiveType.EVENT &&
        this[0].deadline == this[1].deadline

data class TaskParseResult(
    val draft: TaskDraft,
    val linkedDrafts: List<TaskDraft> = listOf(draft),
    val issues: List<String> = emptyList(),
)

data class TaskDraftValidationResult(
    val isValid: Boolean,
    val errors: List<String> = emptyList(),
)

data class ReminderEvent(
    val id: String = UUID.randomUUID().toString(),
    val taskId: String,
    val scheduledTime: Instant,
    val actualFireTime: Instant? = null,
    val sequenceNumber: Int,
    val alarmManagerId: Int,
    val primitiveType: PrimitiveType = PrimitiveType.TASK,
    val preEventProfile: PreEventProfile? = null,
    val minutesBeforeAnchor: Long? = null,
    val reminderLabel: String? = null,
    val status: ReminderStatus = ReminderStatus.SCHEDULED,
    val schedulerMode: SchedulerMode = SchedulerMode.RULE_BASED,
)

data class InteractionEvent(
    val id: String = UUID.randomUUID().toString(),
    val taskId: String,
    val reminderId: String? = null,
    val type: InteractionType,
    val timestamp: Instant = Instant.now(),
    val responseDelaySeconds: Long = 0,
    val escalationApplied: Boolean = false,
    val metadata: Map<String, String> = emptyMap(),
)

data class BehaviorProfile(
    val productiveStartHour: Int = 9,
    val productiveEndHour: Int = 21,
    val averageResponseMinutes: Int = 30,
    val snoozeRate: Float = 0f,
    val totalInteractions: Int = 0,
    val totalCompletions: Int = 0,
    val categorySnoozeRates: Map<TaskCategory, Float> = emptyMap(),
    val categoryCompletionRates: Map<TaskCategory, Float> = emptyMap(),
)

data class ParserContext(
    val now: ZonedDateTime = ZonedDateTime.now(ZoneId.of("Asia/Kolkata")),
    val zoneId: ZoneId = ZoneId.of("Asia/Kolkata"),
    val domainHints: Map<String, String> = emptyMap(),
)

data class SchedulingContext(
    val profile: BehaviorProfile,
    val interactionHistory: List<InteractionEvent>,
    val now: Instant = Instant.now(),
)

data class AlarmActionOption(
    val type: InteractionType,
    val label: String,
    val emphasis: ActionEmphasis,
    val requiresInput: Boolean = false,
)

data class TaskMetrics(
    val completedCount: Int = 0,
    val dismissedCount: Int = 0,
    val overdueCount: Int = 0,
    val onTimeRatio: Float = 0f,
)

data class DiagnosticsSnapshot(
    val capabilityState: AlarmCapabilityState = AlarmCapabilityState.READY,
    val capabilities: AlarmCapabilities = AlarmCapabilities(),
    val nextReminder: ReminderEvent? = null,
    val lastFiredReminder: ReminderEvent? = null,
    val modelInstallState: ModelInstallState = ModelInstallState(),
    val activeSchedulerMode: SchedulerMode = SchedulerMode.RULE_BASED,
    val rlReadiness: RlReadiness = RlReadiness.NotReady("Not enough interaction history"),
    val warnings: List<String> = emptyList(),
)

data class UserSettings(
    val onboardingCompleted: Boolean = false,
    val diagnosticsEnabled: Boolean = true,
    val adaptiveSchedulingEnabled: Boolean = true,
    val rlSchedulingEnabled: Boolean = true,
    val importedModelPath: String? = null,
)

enum class ModelAvailability {
    NOT_INSTALLED,
    IMPORTING,
    READY,
    FAILED,
}

/** Whether an installed model actually runs; a file on disk alone says nothing about that. */
enum class ModelEngineStatus {
    IDLE,
    LOADING,
    READY,
    FAILED,
}

data class ModelInstallState(
    val availability: ModelAvailability = ModelAvailability.NOT_INSTALLED,
    val modelPath: String? = null,
    val checksum: String? = null,
    val sizeBytes: Long = 0,
    val message: String? = null,
    val engine: ModelEngineStatus = ModelEngineStatus.IDLE,
)

sealed interface RlReadiness {
    data object Ready : RlReadiness
    data class NotReady(val reason: String) : RlReadiness
}

data class RlRecommendation(
    val nextReminderDelayHours: Int,
    val confidence: Float,
)

data class RlTrainingSummary(
    val trained: Boolean,
    val episodesUsed: Int,
    val message: String,
)

interface TaskParser {
    /** The best reading available. With a model installed this can take seconds to minutes. */
    suspend fun parse(rawInput: String, context: ParserContext): TaskParseResult

    /** The reading that needs no model, for whoever doesn't want to wait. */
    suspend fun parseQuickly(rawInput: String, context: ParserContext): TaskParseResult
}

data class TaskSplitSuggestion(
    val firstTitle: String,
    val firstEffortMinutes: Int,
    val secondTitle: String,
    val secondEffortMinutes: Int,
)

/** Suggests a semantically meaningful two-way breakdown of a task using the on-device model. */
interface TaskSplitter {
    suspend fun suggestSplit(task: Task): TaskSplitSuggestion?
}

data class RescheduleSuggestion(
    val newDeadline: Instant,
    val reason: String,
)

/**
 * Suggests a smarter reschedule time than a flat "+1 day" — one that accounts for the user's
 * productive hours, the task's category/effort, and the original deadline.
 */
interface TaskRescheduleAdvisor {
    suspend fun suggestReschedule(task: Task, profile: BehaviorProfile): RescheduleSuggestion?
}

/**
 * Suggests how long to snooze for, instead of a one-size-fits-all fixed duration, given the
 * task's own context. `isLongSnooze` mirrors which of the two mutually-exclusive snooze tiers
 * [AlarmActionResolver] decided to offer (short: task is urgent; long: plenty of time left) —
 * the suggested minutes must stay within that tier's intent, not cross into the other one.
 */
interface TaskSnoozeAdvisor {
    suspend fun suggestSnoozeMinutes(task: Task, isLongSnooze: Boolean): Int?
}

/** Suggests a concrete deadline when a captured task is too vague to resolve one automatically. */
interface TaskClarificationAdvisor {
    suspend fun suggestDeadline(draft: TaskDraft): Instant?
}

interface TaskDraftValidator {
    fun validate(draft: TaskDraft): TaskDraftValidationResult
}

interface TaskRepository {
    fun observeActiveTasks(): Flow<List<Task>>
    fun observeArchivedTasks(): Flow<List<Task>>
    fun observeTask(taskId: String): Flow<Task?>
    fun observeTaskMetrics(): Flow<TaskMetrics>
    fun observeReminders(taskId: String): Flow<List<ReminderEvent>>
    fun observeInteractions(taskId: String): Flow<List<InteractionEvent>>
    fun observeNextReminder(): Flow<ReminderEvent?>
    fun observeLastTriggeredReminder(): Flow<ReminderEvent?>
    suspend fun getTask(taskId: String): Task?
    suspend fun getReminder(reminderId: String): ReminderEvent?
    suspend fun getAllScheduledReminders(): List<ReminderEvent>
    suspend fun upsertTask(task: Task): Task
    suspend fun replaceReminders(taskId: String, reminders: List<ReminderEvent>)
    /** Writes back changes to existing reminders (status, time) without touching the task's others. */
    suspend fun updateReminders(reminders: List<ReminderEvent>)
    suspend fun markReminderDelivered(reminderId: String, firedAt: Instant)
    suspend fun recordInteraction(event: InteractionEvent)
    suspend fun updateTaskStatus(taskId: String, status: TaskStatus, completedAt: Instant? = null)
    suspend fun markOverdueTasks(now: Instant)
}

interface SchedulerPolicy {
    val mode: SchedulerMode
    suspend fun schedule(task: Task, context: SchedulingContext): List<ReminderEvent>
}

interface AlarmActionResolver {
    fun resolve(task: Task, history: List<InteractionEvent>, now: Instant = Instant.now()): List<AlarmActionOption>
}

interface AlarmRegistrar {
    suspend fun register(reminders: List<ReminderEvent>)
    suspend fun cancel(reminders: List<ReminderEvent>)
    suspend fun cancelForTask(taskId: String)
    suspend fun refreshAll()
}

interface BehaviorProfileRepository {
    fun observeProfile(): Flow<BehaviorProfile>
    suspend fun getProfile(): BehaviorProfile
    suspend fun seedDefaults(profile: BehaviorProfile)
    suspend fun updateFromInteraction(task: Task, event: InteractionEvent)
}

interface RlTrainer {
    fun observeReadiness(): Flow<RlReadiness>
    suspend fun maybeTrain(): RlTrainingSummary
    suspend fun recommend(task: Task, context: SchedulingContext): RlRecommendation?
}

interface ModelInstaller {
    fun observeState(): Flow<ModelInstallState>
    suspend fun installBundledModelIfAvailable(): ModelInstallState
    suspend fun installFromCompanionKit(sourcePath: String, expectedChecksum: String? = null): ModelInstallState
    suspend fun reset()

    /**
     * Loads the model into memory ahead of time (paying the multi-gigabyte-file, potentially
     * minutes-long cold-load cost once, proactively, rather than on the user's first real
     * capture) so a subsequent parse/split/reschedule/snooze/clarification call only pays actual
     * inference latency. Safe to call redundantly — a no-op if already warm or the model isn't
     * ready yet. Should never throw; callers fire this from app startup and don't need to react
     * to failure (a later real Gemma call will surface it the normal way and fall back).
     *
     * [retry] starts over after a failure, which is otherwise remembered and not repeated.
     */
    suspend fun warmUp(retry: Boolean = false)
}

interface DiagnosticsRepository {
    fun observeSnapshot(): Flow<DiagnosticsSnapshot>
    suspend fun refreshNow(): DiagnosticsSnapshot
}

interface SettingsRepository {
    fun observeSettings(): Flow<UserSettings>
    suspend fun current(): UserSettings
    suspend fun update(transform: (UserSettings) -> UserSettings)
}

@Serializable
data object SplashRoute

@Serializable
data object OnboardingRoute

@Serializable
data object CaptureRoute

@Serializable
data object TasksRoute

@Serializable
data class TaskDetailRoute(val taskId: String)

@Serializable
data object ArchiveRoute

@Serializable
data object SettingsRoute

@Serializable
data object DiagnosticsRoute
