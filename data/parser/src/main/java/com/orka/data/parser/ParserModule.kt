package com.orka.data.parser

import android.content.Context
import com.orka.core.model.BehaviorProfile
import com.orka.core.model.ClarificationReason
import com.orka.core.model.ModelAvailability
import com.orka.core.model.ModelInstallState
import com.orka.core.model.ModelInstaller
import com.orka.core.model.ParserContext
import com.orka.core.model.PrimitiveType
import com.orka.core.model.RescheduleSuggestion
import com.orka.core.model.Task
import com.orka.core.model.TaskClarificationAdvisor
import com.orka.core.model.TaskDraft
import com.orka.core.model.TaskDraftValidationResult
import com.orka.core.model.TaskDraftValidator
import com.orka.core.model.TaskParseResult
import com.orka.core.model.TaskParser
import com.orka.core.model.TaskRescheduleAdvisor
import com.orka.core.model.TaskSnoozeAdvisor
import com.orka.core.model.TaskSplitSuggestion
import com.orka.core.model.TaskSplitter
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MODEL_FILE_NAME = "gemma-4-E4B-it.litertlm"
private const val MODEL_CONFIG_FILE_NAME = "orka_model_config.txt"
private const val MODEL_MIN_VALID_SIZE_BYTES = 10 * 1024 * 1024L

/**
 * Manually `adb push`ed once to this well-known, world-readable device path — never bundled
 * into the APK. Keeping the model out of app builds means every subsequent `assembleDebug` /
 * `installDebug` is a lightweight APK instead of re-shipping several gigabytes each time.
 */
private const val DEVICE_PUSHED_MODEL_DIR = "/data/local/tmp"

/**
 * Everything about reading a task that doesn't change between calls. Kept short, as every word is
 * read by the phone on every capture; optional fields are left out of the answer for the same
 * reason. The parser of the answer copes with fields that are missing, extra or misspelt.
 */
internal val PARSE_SYSTEM_INSTRUCTION = """
    You turn one sentence into JSON for a reminder app. Output only the JSON: no explanation, no markdown.

    WHAT IT IS (primitive_type):
    - TASK: something to finish by a deadline. "Submit assignment by Friday 11:59pm"
    - EVENT: something that happens at a time. "Meeting at 9pm", "Flight on 15 March at 6:45am"
    - Preparing for an event is both. Return an array: first the TASK (due when the event starts), then the EVENT. "Prepare slides for the Monday presentation"
    - Several separate things to do: return an array with one object for each.

    WORKING OUT THE TIME (IST; the current date and time are given):
    - Time without a date: today, or tomorrow if that time has passed today.
    - "Tomorrow" is the next date. "This Friday" or "Friday" is the coming one. "Next Friday" is in the following week, Monday to Sunday.
    - Date without a year: the next time that date comes.
    - "This week": Sunday 23:59. "End of day" or "EOD": today 23:59.
    - Early morning 06:00, morning 09:00, mid-morning 10:30, afternoon 14:00, evening 18:00, night or tonight 21:00, late night 23:00.
    - No AM or PM: 1 to 6 is PM. 12 is noon. 7 to 11 is AM on another day, and whichever comes next if it is today.

    FIELDS (leave out any that don't apply):
    - "primitive_type": "TASK" or "EVENT"
    - "title": short, without the time
    - "deadline_timestamp": when it is due or starts, like "2025-04-02T21:00:00+05:30"
    - "deadline_confidence": 0.0 to 1.0. Below 0.75 if you had to guess.
    - "event_duration_minutes": events only
    - "pre_event_profile": events only. "MEETING", "EXAM", "APPOINTMENT", "TRAVEL", "CALL" or "DEADLINE_EVENT"
    - "clarification_reason": only if the time can't be worked out, and then without deadline_timestamp. "no_deadline_detected" (none given), "vague_temporal_expression" (soon, later), "ambiguous_day_reference" or "morning_passed" (that part of today is over)
    - "temporal_expression_raw": the words that say when
    - "category": "ACADEMIC", "PERSONAL", "PROFESSIONAL", "CLUB", "HEALTH", "FINANCIAL" or "OTHER"
    - "estimated_effort_minutes": how long the work takes

    EXAMPLES, for Wednesday 02 April 2025, 14:35:
    "Submit the ML assignment by Friday 11:59pm"
    {"primitive_type":"TASK","title":"Submit the ML assignment","deadline_timestamp":"2025-04-04T23:59:00+05:30","deadline_confidence":0.95,"temporal_expression_raw":"Friday 11:59pm","category":"ACADEMIC","estimated_effort_minutes":120}

    "Prepare slides for Monday presentation"
    [{"primitive_type":"TASK","title":"Prepare slides","deadline_timestamp":"2025-04-07T09:00:00+05:30","deadline_confidence":0.6,"temporal_expression_raw":"Monday","category":"PROFESSIONAL","estimated_effort_minutes":120},{"primitive_type":"EVENT","title":"Presentation","deadline_timestamp":"2025-04-07T09:00:00+05:30","deadline_confidence":0.6,"event_duration_minutes":60,"pre_event_profile":"MEETING","temporal_expression_raw":"Monday","category":"PROFESSIONAL"}]

    "Pay the hostel bill"
    {"primitive_type":"TASK","title":"Pay the hostel bill","clarification_reason":"no_deadline_detected","category":"FINANCIAL","estimated_effort_minutes":10}
""".trimIndent()

/** Shared by [DefaultTaskParser] and [DefaultTaskSplitter]: is the on-device model actually usable? */
private fun resolveReadyModelFile(modelState: com.orka.core.model.ModelInstallState): File? {
    val modelFile = modelState.modelPath?.let(::File)
    val ready = modelState.availability == ModelAvailability.READY &&
        modelFile != null &&
        modelFile.canRead() &&
        modelFile.length() > MODEL_MIN_VALID_SIZE_BYTES
    return if (ready) modelFile else null
}

internal val IST_ZONE_ID: ZoneId = ZoneId.of("Asia/Kolkata")

class DefaultTaskDraftValidator @Inject constructor() : TaskDraftValidator {
    override fun validate(draft: TaskDraft): TaskDraftValidationResult {
        val errors = buildList {
            if (draft.title.isBlank()) add("Task title is required.")
            if (draft.clarificationNeeded) add("Clarification is required before confirming this task.")
            if (draft.deadline == null && !draft.clarificationNeeded) add("Deadline is required.")
            if (
                draft.primitiveType == PrimitiveType.EVENT &&
                draft.eventStartTime == null &&
                !draft.clarificationNeeded
            ) {
                add("Event start time is required for event reminders.")
            }
            if (draft.estimatedEffortMinutes <= 0) add("Estimated effort must be positive.")
        }
        return TaskDraftValidationResult(
            isValid = errors.isEmpty(),
            errors = errors,
        )
    }
}

class DefaultTaskParser @Inject constructor(
    private val modelInstaller: ModelInstaller,
    private val languageModel: LanguageModel,
) : TaskParser {
    override suspend fun parse(rawInput: String, context: ParserContext): TaskParseResult {
        // Re-checked (cheap: just exists()/length(), no file I/O) rather than trusting
        // observeState()'s possibly-not-yet-initialized value, so a model pushed after app
        // launch is picked up on the very next capture without requiring a restart.
        val modelFile = resolveReadyModelFile(modelInstaller.installBundledModelIfAvailable())

        val regexDrafts = FallbackTaskParser.parse(rawInput, context.now)
        val modelDrafts = modelFile?.let { gemmaParse(rawInput, context, it) }
            ?.let { flagTimeDisagreement(it, reference = regexDrafts.first()) }
        return resultOf(modelDrafts ?: regexDrafts)
    }

    override suspend fun parseQuickly(rawInput: String, context: ParserContext): TaskParseResult =
        resultOf(FallbackTaskParser.parse(rawInput, context.now))

    private fun resultOf(drafts: List<TaskDraft>) = TaskParseResult(
        draft = drafts.first(),
        linkedDrafts = drafts,
        issues = buildIssues(drafts),
    )

    private suspend fun gemmaParse(
        rawInput: String,
        parserContext: ParserContext,
        modelFile: File,
    ): List<TaskDraft>? {
        val nowIst = parserContext.now.withZoneSameInstant(IST_ZONE_ID)
        val userMessage = """
            CURRENT CONTEXT:
            Date: ${nowIst.dayOfWeek.name.lowercase().replaceFirstChar { it.titlecase() }}, ${"%02d".format(nowIst.dayOfMonth)} ${nowIst.month.name.lowercase().replaceFirstChar { it.titlecase() }} ${nowIst.year}
            Time: ${"%02d:%02d".format(nowIst.hour, nowIst.minute)} IST
            Timezone: Asia/Kolkata (IST, UTC+5:30)

            USER INPUT:
            "$rawInput"

            Output JSON:
        """.trimIndent()

        return languageModel.ask(modelFile.absolutePath, PARSE_SYSTEM_INSTRUCTION, userMessage)
            ?.let { parseGemmaTaskResponse(it, rawInput, parserContext.now.toInstant()) }
    }

    private fun buildIssues(drafts: List<TaskDraft>): List<String> {
        return buildList {
            val primary = drafts.firstOrNull() ?: return@buildList
            primary.clarificationReason?.let { reason ->
                add(
                    when (reason) {
                        ClarificationReason.NO_DEADLINE_DETECTED -> "When does this need to happen?"
                        ClarificationReason.VAGUE_TEMPORAL_EXPRESSION -> "When exactly? That time expression is too vague to schedule."
                        ClarificationReason.AMBIGUOUS_DAY_REFERENCE -> "The day reference is ambiguous. Please pick the exact date."
                        ClarificationReason.MORNING_PASSED -> "That part of the day has already passed. Pick another time."
                        ClarificationReason.AMBIGUOUS_AM_PM -> "Please confirm whether the time is AM or PM."
                        ClarificationReason.DATE_IN_PAST -> "That time has already passed. Pick tomorrow or choose another date."
                    },
                )
            }
            if ("deadline" in primary.lowConfidenceFields && !primary.clarificationNeeded) {
                add("Time was inferred from context. Review highlighted fields before confirming.")
            }
            if ("title" in primary.lowConfidenceFields) {
                add("Task title looks short or ambiguous. Consider rephrasing with more detail.")
            }
        }
    }
}

private val SPLIT_SYSTEM_INSTRUCTION = """
    You are a task-planning assistant. Split ONE task into exactly two smaller, concrete
    sub-tasks that together accomplish the original task. Respond with ONLY a JSON object,
    no explanation, no markdown.

    Fields:
    - "first_title": short, concrete, actionable title for the first half of the work
    - "first_effort_minutes": integer, this half's share of the total effort
    - "second_title": short, concrete, actionable title for the second half of the work
    - "second_effort_minutes": integer, this half's share of the total effort
    first_effort_minutes + second_effort_minutes should add up to approximately the task's total estimated effort.

    Example: TASK "Prepare quarterly report" (180 minutes, PROFESSIONAL)
    Output: {"first_title":"Gather data and outline report","first_effort_minutes":90,"second_title":"Write and format final report","second_effort_minutes":90}
""".trimIndent()

/**
 * Elevates [SPLIT_TASK][com.orka.core.model.InteractionType.SPLIT_TASK] beyond a mechanical
 * "divide the effort in half" by asking Gemma for a breakdown that's actually specific to the
 * task at hand (e.g. "Prepare quarterly report" -> "Gather data and outline" / "Write and format
 * final report" rather than generic "Part 1"/"Part 2"). Returns null whenever the model isn't
 * ready or the response can't be parsed — callers fall back to the mechanical split, exactly
 * like [DefaultTaskParser] falls back to regex parsing.
 */
class DefaultTaskSplitter @Inject constructor(
    private val modelInstaller: ModelInstaller,
    private val languageModel: LanguageModel,
) : TaskSplitter {
    override suspend fun suggestSplit(task: Task): TaskSplitSuggestion? {
        val modelFile = resolveReadyModelFile(modelInstaller.installBundledModelIfAvailable()) ?: return null

        val userMessage = """
            TASK: "${task.title}"
            DETAILS: "${task.description ?: task.title}"
            CATEGORY: ${task.category.name}
            TOTAL ESTIMATED EFFORT: ${task.estimatedEffortMinutes} minutes

            Output JSON:
        """.trimIndent()

        return languageModel.ask(modelFile.absolutePath, SPLIT_SYSTEM_INSTRUCTION, userMessage)
            ?.let { parseSplitResponse(it, task.estimatedEffortMinutes) }
    }

}

internal fun parseSplitResponse(response: String, totalEffort: Int): TaskSplitSuggestion? {
    val answer = objectWith(response, "first_title", "second_title") ?: return null
    val firstTitle = answer.text("first_title")?.take(80) ?: return null
    val secondTitle = answer.text("second_title")?.take(80) ?: return null
    val firstEffort = answer.wholeNumber("first_effort_minutes") ?: return null
    val secondEffort = answer.wholeNumber("second_effort_minutes") ?: return null
    if (firstEffort <= 0 || secondEffort <= 0) return null
    // A total far from the real one means the model lost track of what it was splitting.
    val suggestedTotal = firstEffort.toLong() + secondEffort
    if (suggestedTotal < totalEffort / 4 || suggestedTotal > totalEffort * 4L) return null
    return TaskSplitSuggestion(firstTitle, firstEffort, secondTitle, secondEffort)
}

private val RESCHEDULE_SYSTEM_INSTRUCTION = """
    You are a scheduling assistant. A task needs to be rescheduled to a realistic future
    time. Respond with ONLY a JSON object, no explanation, no markdown.

    Suggest ONE new deadline that is after the current time, ideally falls within the
    user's productive hours, and leaves enough buffer for the estimated effort. Do not
    suggest a time more than 14 days after the current time or the original deadline,
    whichever is later.

    Fields:
    - "new_deadline": ISO 8601 string with IST offset (e.g. "2025-04-05T14:00:00+05:30")
    - "reason": short (under 12 words) human-readable reason for this choice

    Example: TASK "Submit expense report" (ACADEMIC, 30 minutes), original deadline
    2025-04-02T23:59:00+05:30, current time 2025-04-03T08:10:00+05:30, productive hours
    9:00 to 21:00.
    Output: {"new_deadline":"2025-04-03T10:00:00+05:30","reason":"This morning, well within your productive hours"}
""".trimIndent()

/**
 * Elevates the "Reschedule" action beyond a flat "+1 day": asks Gemma for a new deadline that
 * accounts for the user's actual productive hours and the task's category/effort, rather than
 * blindly pushing the same time-of-day forward regardless of whether that time ever worked for
 * this user. Falls back to the mechanical +1 day whenever the model isn't ready, its suggestion
 * doesn't parse, or lands somewhere implausible (in the past, or absurdly far out).
 */
class DefaultTaskRescheduleAdvisor @Inject constructor(
    private val modelInstaller: ModelInstaller,
    private val languageModel: LanguageModel,
) : TaskRescheduleAdvisor {
    override suspend fun suggestReschedule(task: Task, profile: BehaviorProfile): RescheduleSuggestion? {
        val modelFile = resolveReadyModelFile(modelInstaller.installBundledModelIfAvailable()) ?: return null

        val nowIst = ZonedDateTime.now(IST_ZONE_ID)
        val originalDeadlineIst = task.deadline.atZone(IST_ZONE_ID)
        val userMessage = """
            TASK: "${task.title}"
            CATEGORY: ${task.category.name}
            ESTIMATED EFFORT: ${task.estimatedEffortMinutes} minutes
            ORIGINAL DEADLINE (missed): ${originalDeadlineIst.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)}
            CURRENT TIME: ${nowIst.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)}
            USER'S USUAL PRODUCTIVE HOURS: ${profile.productiveStartHour}:00 to ${profile.productiveEndHour}:00 IST

            Output JSON:
        """.trimIndent()

        return languageModel.ask(modelFile.absolutePath, RESCHEDULE_SYSTEM_INSTRUCTION, userMessage)
            ?.let { parseRescheduleResponse(it, task.deadline, Instant.now()) }
    }

}

internal fun parseRescheduleResponse(response: String, originalDeadline: Instant, now: Instant): RescheduleSuggestion? {
    val answer = objectWith(response, "new_deadline") ?: return null
    val newDeadline = parseModelTimestamp(answer.text("new_deadline")) ?: return null

    // Must be a real reschedule into a sane future window, not a hallucinated time in the past or
    // absurdly far out. Measured from today for tasks that are already long overdue.
    if (newDeadline.isBefore(now.plusSeconds(60))) return null
    if (newDeadline.isAfter(maxOf(originalDeadline, now).plus(Duration.ofDays(14)))) return null
    // The time is the suggestion; a missing reason is no ground to throw it away.
    return RescheduleSuggestion(newDeadline = newDeadline, reason = answer.text("reason").orEmpty().take(120))
}

private const val SHORT_SNOOZE_MIN_MINUTES = 5
private const val SHORT_SNOOZE_MAX_MINUTES = 120
private const val LONG_SNOOZE_MIN_MINUTES = 60
private const val LONG_SNOOZE_MAX_MINUTES = 360

/**
 * Elevates the fixed 30-minute/3-hour snooze buttons: asks Gemma for a duration that actually
 * fits the task (a quick 10-minute call vs. a 90-minute report review shouldn't get the same
 * "snooze 30 min" treatment). Bounded to the tier [AlarmActionResolver] already decided on —
 * this only adjusts the number within that tier, never which tier is offered. Falls back to the
 * caller's fixed default whenever the model isn't ready or its answer falls outside those bounds.
 */
class DefaultTaskSnoozeAdvisor @Inject constructor(
    private val modelInstaller: ModelInstaller,
    private val languageModel: LanguageModel,
) : TaskSnoozeAdvisor {
    override suspend fun suggestSnoozeMinutes(task: Task, isLongSnooze: Boolean): Int? {
        val modelFile = resolveReadyModelFile(modelInstaller.installBundledModelIfAvailable()) ?: return null

        val (minMinutes, maxMinutes) = if (isLongSnooze) {
            LONG_SNOOZE_MIN_MINUTES to LONG_SNOOZE_MAX_MINUTES
        } else {
            SHORT_SNOOZE_MIN_MINUTES to SHORT_SNOOZE_MAX_MINUTES
        }

        // Built per-call rather than hoisted to a top-level constant since the two snooze tiers
        // have different min/max bounds baked into the instructional text itself — still kept
        // entirely out of the user message, same as every other advisor here.
        val systemInstruction = """
            You are helping decide how long to snooze a task reminder. Respond with ONLY a JSON
            object, no explanation, no markdown.

            Suggest how many minutes to wait before reminding again. The value MUST be between
            $minMinutes and $maxMinutes minutes.

            Fields:
            - "snooze_minutes": integer between $minMinutes and $maxMinutes
        """.trimIndent()

        val userMessage = """
            TASK: "${task.title}"
            CATEGORY: ${task.category.name}
            ESTIMATED EFFORT: ${task.estimatedEffortMinutes} minutes
            SNOOZE TIER: ${if (isLongSnooze) "long — this task still has plenty of time left" else "short — this task is urgent"}

            Output JSON:
        """.trimIndent()

        // Runs on every alarm without being asked for, so it must never trigger a cold model load.
        return languageModel.ask(modelFile.absolutePath, systemInstruction, userMessage, isSuggestion = true)
            ?.let { reply -> objectWith(reply, "snooze_minutes")?.wholeNumber("snooze_minutes") }
            ?.takeIf { it in minMinutes..maxMinutes }
    }
}

private val CLARIFICATION_SYSTEM_INSTRUCTION = """
    You are a scheduling assistant. The task below has no clear deadline. Suggest ONE
    concrete, reasonable deadline for it. Respond with ONLY a JSON object, no
    explanation, no markdown.

    The deadline must be in the future and within the next 30 days.

    Fields:
    - "deadline": ISO 8601 string with IST offset (e.g. "2025-04-05T18:00:00+05:30")
""".trimIndent()

/**
 * Elevates the Capture flow's clarification quick-picks beyond generic "Today 6pm"/"Tomorrow
 * 9am" defaults when the input was too vague to resolve a deadline at all: asks Gemma for one
 * concrete deadline suggestion tailored to what the task actually is. Presented as an *extra*
 * option alongside the existing static ones (never replaces them) so there's always a
 * deterministic choice available regardless of whether this succeeds.
 */
class DefaultTaskClarificationAdvisor @Inject constructor(
    private val modelInstaller: ModelInstaller,
    private val languageModel: LanguageModel,
) : TaskClarificationAdvisor {
    override suspend fun suggestDeadline(draft: TaskDraft): Instant? {
        val modelFile = resolveReadyModelFile(modelInstaller.installBundledModelIfAvailable()) ?: return null

        val nowIst = ZonedDateTime.now(IST_ZONE_ID)
        val userMessage = """
            TASK: "${draft.title.ifBlank { draft.rawInput }}"
            RAW INPUT: "${draft.rawInput}"
            CATEGORY: ${draft.category.name}
            ESTIMATED EFFORT: ${draft.estimatedEffortMinutes} minutes
            CURRENT TIME: ${nowIst.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)}

            Output JSON:
        """.trimIndent()

        val reply = languageModel.ask(modelFile.absolutePath, CLARIFICATION_SYSTEM_INSTRUCTION, userMessage, isSuggestion = true) ?: return null
        val deadline = parseModelTimestamp(objectWith(reply, "deadline")?.text("deadline")) ?: return null
        val now = Instant.now()
        return deadline.takeIf { it.isAfter(now.plusSeconds(60)) && it.isBefore(now.plus(Duration.ofDays(30))) }
    }
}

@Singleton
class CompanionKitModelInstaller @Inject constructor(
    @ApplicationContext private val context: Context,
    private val languageModel: LanguageModel,
) : ModelInstaller {
    private val modelDirectory = File(context.filesDir, "model").apply { mkdirs() }
    private val installMutex = Mutex()
    private val installerScope = CoroutineScope(Dispatchers.IO)
    private val state = MutableStateFlow(ModelInstallState())

    init {
        installerScope.launch {
            installBundledModelIfAvailable()
        }
    }

    override fun observeState(): Flow<ModelInstallState> = combine(state, languageModel.status) { file, engine -> file.copy(engine = engine) }

    /**
     * Detects a model made available on the device without repackaging it into the APK:
     * highest priority goes to whatever [MODEL_CONFIG_FILE_NAME] points at (for switching
     * between different pushed `.litertlm` files — e.g. to A/B test model size/quality/latency
     * on-device — without a rebuild), then a one-time `adb push <model> $DEVICE_PUSHED_MODEL_PATH`,
     * then a prior [installFromCompanionKit] copy already sitting in app-private storage. The
     * pushed file is used in place directly (no copy) since it's already gigabytes in size —
     * duplicating it into app storage would waste that much disk again for no benefit.
     */
    override suspend fun installBundledModelIfAvailable(): ModelInstallState {
        return withContext(Dispatchers.IO) {
            installMutex.withLock {
                val configured = resolveConfiguredModelFile()
                if (configured != null) {
                    return@withLock ModelInstallState(
                        availability = ModelAvailability.READY,
                        modelPath = configured.absolutePath,
                        sizeBytes = configured.length(),
                        message = "Model selected via $MODEL_CONFIG_FILE_NAME: ${configured.name}.",
                    ).also { state.value = it }
                }

                val importedCopy = installedModelFile()
                if (importedCopy.canRead() && importedCopy.length() > MODEL_MIN_VALID_SIZE_BYTES) {
                    return@withLock ModelInstallState(
                        availability = ModelAvailability.READY,
                        modelPath = importedCopy.absolutePath,
                        sizeBytes = importedCopy.length(),
                        message = "Imported model ready.",
                    ).also { state.value = it }
                }

                val pushed = pushedModelFile()
                if (!pushed.canRead() || pushed.length() <= MODEL_MIN_VALID_SIZE_BYTES) {
                    return@withLock ModelInstallState(
                        availability = ModelAvailability.NOT_INSTALLED,
                        message = "Push the model once via: adb push $MODEL_FILE_NAME ${pushed.path}",
                    ).also { state.value = it }
                }

                return@withLock ModelInstallState(
                    availability = ModelAvailability.READY,
                    modelPath = pushed.absolutePath,
                    sizeBytes = pushed.length(),
                    message = "Model detected at ${pushed.path}.",
                ).also { state.value = it }
            }
        }
    }

    /**
     * Reads `$DEVICE_PUSHED_MODEL_DIR/$MODEL_CONFIG_FILE_NAME` if present — a plain text file
     * containing either a bare filename (resolved inside $DEVICE_PUSHED_MODEL_DIR) or an
     * absolute path, naming whichever pushed `.litertlm` file should actually be used. Lets you
     * push several candidate models side by side and switch between them with just:
     *   adb push some-other-model.litertlm /data/local/tmp/
     *   adb shell "echo some-other-model.litertlm > /data/local/tmp/$MODEL_CONFIG_FILE_NAME"
     * without reinstalling the app. Absent, blank, or pointing at a missing/too-small file all
     * fall through silently to the normal default-filename detection below.
     */
    private fun resolveConfiguredModelFile(): File? {
        val configFile = File(DEVICE_PUSHED_MODEL_DIR, MODEL_CONFIG_FILE_NAME)
        if (!configFile.exists()) return null
        val configuredName = runCatching { configFile.readText().trim() }.getOrNull()
        if (configuredName.isNullOrBlank()) return null
        val candidate = if (configuredName.startsWith("/")) {
            File(configuredName)
        } else {
            File(DEVICE_PUSHED_MODEL_DIR, configuredName)
        }
        return candidate.takeIf { it.canRead() && it.length() > MODEL_MIN_VALID_SIZE_BYTES }
    }

    override suspend fun installFromCompanionKit(
        sourcePath: String,
        expectedChecksum: String?,
    ): ModelInstallState {
        return withContext(Dispatchers.IO) {
            installMutex.withLock {
                state.value = ModelInstallState(availability = ModelAvailability.IMPORTING, message = "Importing model kit...")
                val source = File(sourcePath)
                if (!source.exists()) {
                    return@withLock updateFailure("Model file was not found at $sourcePath")
                }

                return@withLock runCatching {
                    val target = installedModelFile()
                    languageModel.unload()
                    source.copyTo(target, overwrite = true)
                    val checksum = sha256(target)
                    if (expectedChecksum != null && checksum != expectedChecksum) {
                        target.delete()
                        updateFailure("Checksum mismatch for imported model.")
                    } else {
                        ModelInstallState(
                            availability = ModelAvailability.READY,
                            modelPath = target.absolutePath,
                            checksum = checksum,
                            sizeBytes = target.length(),
                            message = "Model ready.",
                        ).also { state.value = it }
                    }
                }.getOrElse { throwable ->
                    updateFailure(throwable.message ?: "Failed to import model kit.")
                }
            }
        }
    }

    override suspend fun reset() {
        languageModel.unload()
        installMutex.withLock { installedModelFile().delete() }
        // A model pushed to /data/local/tmp is still there and will be used by the next parse, so
        // report what is actually available rather than a "not installed" that isn't true.
        installBundledModelIfAvailable()
    }

    override suspend fun warmUp(retry: Boolean) {
        val modelFile = resolveReadyModelFile(installBundledModelIfAvailable()) ?: return
        languageModel.load(modelFile.absolutePath, retry)
    }

    private fun installedModelFile(): File = File(modelDirectory, MODEL_FILE_NAME)

    private fun pushedModelFile(): File = File(DEVICE_PUSHED_MODEL_DIR, MODEL_FILE_NAME)

    private fun updateFailure(message: String): ModelInstallState {
        return ModelInstallState(
            availability = ModelAvailability.FAILED,
            message = message,
        ).also { state.value = it }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ParserBindingsModule {
    @Binds
    abstract fun bindTaskParser(impl: DefaultTaskParser): TaskParser

    @Binds
    abstract fun bindTaskDraftValidator(impl: DefaultTaskDraftValidator): TaskDraftValidator

    @Binds
    abstract fun bindModelInstaller(impl: CompanionKitModelInstaller): ModelInstaller

    @Binds
    abstract fun bindModelLoader(impl: LiteRtModelLoader): ModelLoader

    @Binds
    abstract fun bindTaskSplitter(impl: DefaultTaskSplitter): TaskSplitter

    @Binds
    abstract fun bindTaskRescheduleAdvisor(impl: DefaultTaskRescheduleAdvisor): TaskRescheduleAdvisor

    @Binds
    abstract fun bindTaskSnoozeAdvisor(impl: DefaultTaskSnoozeAdvisor): TaskSnoozeAdvisor

    @Binds
    abstract fun bindTaskClarificationAdvisor(impl: DefaultTaskClarificationAdvisor): TaskClarificationAdvisor
}
