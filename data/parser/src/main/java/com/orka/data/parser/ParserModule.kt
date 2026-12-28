package com.orka.data.parser

import android.content.Context
import com.orka.core.model.ClarificationReason
import com.orka.core.model.PrimitiveType
import com.orka.core.model.ModelAvailability
import com.orka.core.model.ModelInstallState
import com.orka.core.model.ModelInstaller
import com.orka.core.model.ParserContext
import com.orka.core.model.TaskDraft
import com.orka.core.model.BehaviorProfile
import com.orka.core.model.RescheduleSuggestion
import com.orka.core.model.Task
import com.orka.core.model.TaskDraftValidationResult
import com.orka.core.model.TaskDraftValidator
import com.orka.core.model.TaskParseResult
import com.orka.core.model.TaskParser
import com.orka.core.model.TaskClarificationAdvisor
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
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import kotlinx.serialization.Serializable

private const val MODEL_FILE_NAME = "gemma-4-E4B-it.litertlm"
private const val MODEL_CONFIG_FILE_NAME = "orka_model_config.txt"
private const val MODEL_MIN_VALID_SIZE_BYTES = 10 * 1024 * 1024L

// Every Gemma call site already falls back to a deterministic default on malformed output or a
// thrown exception — but a hang (native engine wedged, extreme thermal throttling) is neither of
// those, it's a coroutine that never resumes. Left unbounded, that would permanently strand
// whichever caller is waiting: worst case is Alarm's SPLIT_TASK/RESCHEDULE, where the same
// coroutine also holds an isProcessingSplit/isHandlingAction re-entrancy flag and a BackHandler
// that swallows back-presses until it clears — an unbounded hang would soft-lock that screen.
// Real-device testing on a mid-range phone showed a single short JSON-structured generation from
// the 4B model legitimately taking well past the previous 20s value under real load — 60s is a
// generous ceiling for genuine inference time without being effectively unbounded.
private const val GEMMA_INFERENCE_TIMEOUT_MS = 60_000L

/**
 * Manually `adb push`ed once to this well-known, world-readable device path — never bundled
 * into the APK. Keeping the model out of app builds means every subsequent `assembleDebug` /
 * `installDebug` is a lightweight APK instead of re-shipping several gigabytes each time.
 */
private const val DEVICE_PUSHED_MODEL_DIR = "/data/local/tmp"

// A CPU-only EngineConfig with no maxNumTokens/cacheDir set (ORKA's original configuration) left
// real device-measured cold loads and inference well past a minute on a mid-range phone. A known
// reference app using the same litertlm API responds in ~10s on comparable hardware with GPU
// backend and an explicit cacheDir — adopted below via an NPU -> GPU -> CPU cascade (neither NPU
// nor GPU delegate support is universal across devices/vendors/drivers, so each tier is tried in
// turn, CPU falling back to an explicit thread count too since the previous `Backend.CPU()` call
// left numOfThreads unspecified).
//
// maxNumTokens is the engine's *total* context budget (prompt + generated output combined, not
// just output) — that reference app's own system prompt is a single ~330-token paragraph, so its
// 1024-token budget was never actually tight for its use case. ORKA's parse() system prompt is a
// different order of magnitude: it embeds three full worked JSON examples as few-shot guidance
// and measures out at ~1700-2100 tokens by itself (measured directly from the source, not
// estimated blind), before the user's input or the model's own JSON output are even counted.
// Copying that reference value verbatim would have left negative room for a response on nearly
// every real call. 4096 comfortably covers the largest prompt plus a generous output budget
// (even the two-object DERIVED_TASK_EVENT array) with real margin, not just enough to not
// immediately break. Doubled to 8192 for headroom, since the budget is a ceiling, not a reservation.
private const val GEMMA_MAX_NUM_TOKENS = 8192

/**
 * Holds a single warm [Engine] for the lifetime of the process. Loading one takes from seconds to
 * minutes, so re-creating it per call (or per ViewModel instance) would make every capture pay that.
 */
private object GemmaEngineHolder {
    private val mutex = Mutex()
    private var engine: Engine? = null

    @Volatile
    private var loadedModelPath: String? = null

    /** True once the model is in memory, i.e. a call costs only inference. */
    fun isWarm(modelPath: String): Boolean = loadedModelPath == modelPath

    // Holds the mutex for the *entire* call, not just engine creation: a native engine closed by
    // reset() while another coroutine is mid-inference is a use-after-close on the JNI side, which
    // no exception handler here could recover from. A single on-device Engine has no concurrent
    // inference to lose by serializing.
    suspend fun <T> use(modelPath: String, context: Context, block: suspend (Engine) -> T): T = mutex.withLock {
        val current = engine
        val active = if (current != null && loadedModelPath == modelPath) {
            current
        } else {
            closeEngine()
            // Loading is one blocking native call that cannot be interrupted. It must therefore not
            // be cancellable either: a caller that goes away (screen closed) or a timeout would drop
            // the finished engine on return, leaking gigabytes and making the next call start over.
            withContext(NonCancellable + Dispatchers.IO) {
                createEngine(modelPath, context).also {
                    engine = it
                    loadedModelPath = modelPath
                }
            }
        }
        block(active)
    }

    suspend fun reset() = mutex.withLock { closeEngine() }

    private fun closeEngine() {
        loadedModelPath = null
        engine?.close()
        engine = null
    }

    // Neither NPU nor GPU delegate support is guaranteed on every device/vendor/driver
    // combination — cascades NPU -> GPU -> CPU, using whichever tier actually succeeds. CPU is
    // the guaranteed-available last resort, with an explicit thread count matching this device's
    // real core count rather than leaving it null/unspecified.
    private fun createEngine(modelPath: String, context: Context): Engine {
        val cacheDir = context.cacheDir.absolutePath

        fun engineConfig(backend: Backend) = EngineConfig(
            modelPath = modelPath,
            backend = backend,
            maxNumTokens = GEMMA_MAX_NUM_TOKENS,
            cacheDir = cacheDir,
        )

        val npuLibraryDir = runCatching { context.applicationInfo.nativeLibraryDir }.getOrNull()
        val npu = npuLibraryDir?.let { tryCreateEngine(engineConfig(Backend.NPU(it))) }
        if (npu != null) return npu

        val gpu = tryCreateEngine(engineConfig(Backend.GPU()))
        if (gpu != null) return gpu

        return Engine(
            engineConfig(Backend.CPU(Runtime.getRuntime().availableProcessors())),
        ).apply { initialize() }
    }

    // A failed initialize() still leaves a constructed Engine holding whatever native resources
    // it managed to allocate before throwing — closing it here (rather than just discarding the
    // reference via the exception unwinding) avoids leaking that partial native state before the
    // next backend tier is attempted.
    private fun tryCreateEngine(config: EngineConfig): Engine? {
        val engine = runCatching { Engine(config) }.getOrNull() ?: return null
        return try {
            engine.initialize()
            engine
        } catch (e: Throwable) {
            runCatching { engine.close() }
            null
        }
    }
}

private fun Message.asText(): String =
    contents.contents.filterIsInstance<Content.Text>().joinToString(separator = "") { it.text }

// Every Gemma call site used to cram its entire prompt — static rules/schema/examples AND the
// per-call task-specific details — into a single plain message via conversation.sendMessage().
// The SDK has a dedicated system-instruction channel (ConversationConfig.systemInstruction) meant
// specifically for the static, unchanging half of a prompt; models are commonly tuned to give it
// different (usually stronger) compliance weight than a same-turn user message, and mixing
// instructional/schema text into "user" content risks the model treating it as conversation
// content rather than an instruction. Every call site below now builds its conversation with only
// the static instructions as the system instruction, sending just the per-call dynamic details as
// the user message.
private fun Engine.createConversationWithSystemInstruction(systemInstruction: String): Conversation =
    createConversation(ConversationConfig(systemInstruction = Contents.of(systemInstruction)))

/**
 * One request/response round with the model, or null if it failed or ran out of time.
 *
 * With [onlyIfWarm] the call is skipped unless the model is already loaded: for suggestions nobody
 * asked for, spending minutes of storage and CPU on a cold load is worse than the default answer.
 */
private suspend fun askGemma(
    modelFile: File,
    context: Context,
    systemInstruction: String,
    userMessage: String,
    onlyIfWarm: Boolean = false,
): String? {
    val path = modelFile.absolutePath
    if (onlyIfWarm && !GemmaEngineHolder.isWarm(path)) return null
    return try {
        GemmaEngineHolder.use(path, context) { engine ->
            engine.createConversationWithSystemInstruction(systemInstruction).use { it.generate(userMessage) }
        }
    } catch (e: CancellationException) {
        // The caller is gone. Swallowing this would carry on doing work for a closed screen.
        throw e
    } catch (e: Throwable) {
        e.printStackTrace()
        null
    }
}

/**
 * sendMessage() blocks in native code and never checks for cancellation, so wrapping it in
 * withTimeout() would only throw the answer away *after* waiting for it in full. Instead a watchdog
 * tells the native side to stop, both on timeout and when the calling coroutine is cancelled.
 */
@OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class) // CoroutineStart.ATOMIC: the finally block must always run
private suspend fun Conversation.generate(userMessage: String): String? = coroutineScope {
    val finished = AtomicBoolean(false)
    val timedOut = AtomicBoolean(false)
    val watchdog = launch(Dispatchers.Default, start = CoroutineStart.ATOMIC) {
        try {
            delay(GEMMA_INFERENCE_TIMEOUT_MS)
            timedOut.set(true)
        } finally {
            if (!finished.get()) runCatching { cancelProcess() }
        }
    }
    try {
        val reply = withContext(Dispatchers.IO) {
            try {
                sendMessage(userMessage)
            } finally {
                finished.set(true)
            }
        }
        if (timedOut.get()) null else reply.asText()
    } finally {
        watchdog.cancelAndJoin()
    }
}

// Static half of parse()'s prompt — classification rules, temporal resolution rules,
// time-of-day/AM-PM defaults, the output schema, and worked examples. None of this changes
// between calls, so it's the system instruction; only the current date/time context and the
// user's actual input are per-call (see gemmaParse()'s userMessage).
private val PARSE_SYSTEM_INSTRUCTION = """
    You are a structured task extraction engine. Your sole job is to parse natural language input and return a valid JSON object conforming to the TaskObject schema. You output only JSON, with no preamble, no explanation, and no markdown.

    INPUT CLASSIFICATION RULES:
    - EVENT: An event is something that happens at a specific time. Has a start time, not a deadline. Examples: "Meeting at 9pm", "Doctor's appointment on Thursday at 11am", "Flight on 15th March at 6:45am".
    - TASK: A task is something the user must complete by a future point. Has a deadline. Examples: "Submit assignment by Friday 11:59pm", "Finish client report before Monday".
    - DERIVED_TASK_EVENT: Preparation/practice for an upcoming moment. Decompose into two linked entities: one EVENT (the presentation/exam/call itself) and one TASK (the preparation work, with the event time as its deadline). Examples: "Prepare slides for the Monday presentation".

    TEMPORAL RESOLUTION RULES:
    1. Time with no date:
       - If specified time is > 30 minutes in future -> resolve to today.
       - If specified time is <= 30 minutes in future -> resolve to today, flag deadline_confidence: 0.6.
       - If specified time has already passed today -> resolve to tomorrow.
    2. "Tomorrow": calendar day following current IST date. "Day after tomorrow": two days after it.
    3. "Tonight"/"This evening": today. "Tonight" defaults to 21:00 IST. "This evening" defaults to 18:00 IST.
    4. "This morning"/"This afternoon": "This morning" defaults to 09:00 IST. "This afternoon" defaults to 14:00 IST. If already passed, set clarification_needed: true and clarification_reason: "morning_passed".
    5. Named day:
       - "This [day]": upcoming occurrence in current week (Mon-Sun). If day passed, set clarification_needed: true.
       - "Next [day]": occurrence in following week.
    6. "This week": Sunday 23:59 IST.
    7. "End of day"/"EOD": today 23:59 IST.
    8. Explicit date: if no year, assume current year if future, next year if past.
    9. "Soon"/"Later"/Vague: set clarification_needed: true, clarification_reason: "vague_temporal_expression".
    10. No temporal expression: set clarification_needed: true, clarification_reason: "no_deadline_detected".

    TIME-OF-DAY DEFAULTS:
    - Morning: 09:00 IST
    - Mid-morning: 10:30 IST
    - Afternoon: 14:00 IST
    - Evening: 18:00 IST
    - Tonight/Night: 21:00 IST
    - Late night: 23:00 IST
    - Dawn/Early morning: 06:00 IST

    AM/PM INFERENCE:
    - 1 to 6 with no AM/PM -> PM.
    - 7 to 11 with no AM/PM -> AM if a morning keyword is present or the date is not today; for today, whichever of AM or PM comes next after the current time.
    - 12 with no AM/PM -> noon (12pm) unless midnight/raat is present.

    OUTPUT SCHEMA:
    If type is DERIVED_TASK_EVENT, return a JSON array containing two objects (the TASK first, then the EVENT). For all other types, return a single JSON object.
    Fields:
    - "primitive_type": "EVENT", "TASK", or "DERIVED_TASK_EVENT"
    - "title": string (short title)
    - "description": string (original input)
    - "deadline_timestamp": ISO 8601 string with IST offset (e.g. "2025-04-02T21:00:00+05:30") or null (for TASK entities, this is the deadline; for EVENT, same as event_start_time)
    - "deadline_confidence": float between 0.0 and 1.0
    - "event_start_time": ISO 8601 string with IST offset or null
    - "event_duration_minutes": integer or null (e.g., meeting=60, appointment=30, exam=180, call=15)
    - "pre_event_profile": "MEETING", "EXAM", "APPOINTMENT", "TRAVEL", "CALL", "DEADLINE_EVENT" or null
    - "clarification_needed": boolean
    - "clarification_reason": "no_deadline_detected", "vague_temporal_expression", "ambiguous_day_reference", "morning_passed", "ambiguous_am_pm", "date_in_past" or null
    - "resolved_timezone": "Asia/Kolkata"
    - "temporal_expression_raw": string or null
    - "category": "ACADEMIC", "PERSONAL", "PROFESSIONAL", "CLUB", "HEALTH", "FINANCIAL", "OTHER"
    - "estimated_effort_minutes": integer

    WORKED EXAMPLES:
    Example 1: "Submit the ML assignment by Friday 11:59pm" (context: Wednesday 02 Apr 2025, 14:35 IST)
    Output: {"primitive_type":"TASK","title":"Submit the ML assignment","description":"Submit the ML assignment by Friday 11:59pm","deadline_timestamp":"2025-04-04T23:59:00+05:30","deadline_confidence":0.95,"event_start_time":null,"event_duration_minutes":null,"pre_event_profile":null,"clarification_needed":false,"clarification_reason":null,"resolved_timezone":"Asia/Kolkata","temporal_expression_raw":"Friday 11:59pm","category":"ACADEMIC","estimated_effort_minutes":120}

    Example 2: "Meeting at 9pm" (context: Wednesday 02 Apr 2025, 14:35 IST)
    Output: {"primitive_type":"EVENT","title":"Meeting","description":"Meeting at 9pm","deadline_timestamp":"2025-04-02T21:00:00+05:30","deadline_confidence":0.95,"event_start_time":"2025-04-02T21:00:00+05:30","event_duration_minutes":60,"pre_event_profile":"MEETING","clarification_needed":false,"clarification_reason":null,"resolved_timezone":"Asia/Kolkata","temporal_expression_raw":"9pm","category":"OTHER","estimated_effort_minutes":45}

    Example 3: "Prepare slides for Monday presentation" (context: Wednesday 02 Apr 2025, 14:35 IST)
    Output: [{"primitive_type":"TASK","title":"Prepare slides","description":"Prepare slides for Monday presentation","deadline_timestamp":"2025-04-07T09:00:00+05:30","deadline_confidence":0.65,"event_start_time":null,"event_duration_minutes":null,"pre_event_profile":null,"clarification_needed":false,"clarification_reason":null,"resolved_timezone":"Asia/Kolkata","temporal_expression_raw":"Monday","category":"PROFESSIONAL","estimated_effort_minutes":120},{"primitive_type":"EVENT","title":"Presentation","description":"Prepare slides for Monday presentation","deadline_timestamp":"2025-04-07T09:00:00+05:30","deadline_confidence":0.65,"event_start_time":"2025-04-07T09:00:00+05:30","event_duration_minutes":60,"pre_event_profile":"MEETING","clarification_needed":false,"clarification_reason":null,"resolved_timezone":"Asia/Kolkata","temporal_expression_raw":"Monday","category":"PROFESSIONAL","estimated_effort_minutes":120}]
""".trimIndent()

/** Shared by [DefaultTaskParser] and [DefaultTaskSplitter]: is the on-device model actually usable? */
private fun resolveReadyModelFile(modelState: com.orka.core.model.ModelInstallState): File? {
    val modelFile = modelState.modelPath?.let(::File)
    val ready = modelState.availability == ModelAvailability.READY &&
        modelFile != null &&
        modelFile.exists() &&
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
    @ApplicationContext private val context: Context,
    private val modelInstaller: ModelInstaller,
) : TaskParser {
    override suspend fun parse(rawInput: String, context: ParserContext): TaskParseResult {
        // Re-checked (cheap: just exists()/length(), no file I/O) rather than trusting
        // observeState()'s possibly-not-yet-initialized value, so a model pushed after app
        // launch is picked up on the very next capture without requiring a restart.
        val modelFile = resolveReadyModelFile(modelInstaller.installBundledModelIfAvailable())

        val regexDrafts = FallbackTaskParser.parse(rawInput, context.now)
        val modelDrafts = modelFile?.let { gemmaParse(rawInput, context, it) }
            ?.let { flagTimeDisagreement(it, reference = regexDrafts.first()) }
        val finalDrafts = modelDrafts ?: regexDrafts

        return TaskParseResult(
            draft = finalDrafts.first(),
            linkedDrafts = finalDrafts,
            issues = buildIssues(finalDrafts),
        )
    }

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

        return askGemma(modelFile, context, PARSE_SYSTEM_INSTRUCTION, userMessage)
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

@Serializable
private data class LlmTaskSplit(
    val first_title: String,
    val first_effort_minutes: Int,
    val second_title: String,
    val second_effort_minutes: Int,
)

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
    @ApplicationContext private val context: Context,
    private val modelInstaller: ModelInstaller,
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

        return askGemma(modelFile, context, SPLIT_SYSTEM_INSTRUCTION, userMessage)
            ?.let { parseSplitResponse(it, task.estimatedEffortMinutes) }
    }

}

internal fun parseSplitResponse(response: String, totalEffort: Int): TaskSplitSuggestion? {
    val parsed = decodeOrNull<LlmTaskSplit>(response) ?: return null
    if (parsed.first_title.isBlank() || parsed.second_title.isBlank()) return null
    if (parsed.first_effort_minutes <= 0 || parsed.second_effort_minutes <= 0) return null
    // Sanity-check the model didn't wildly invent a total unrelated to the real one
    // (e.g. hallucinating minutes that don't reflect the task's actual scope).
    val suggestedTotal = parsed.first_effort_minutes.toLong() + parsed.second_effort_minutes
    if (suggestedTotal < totalEffort / 4 || suggestedTotal > totalEffort * 4L) return null

    return TaskSplitSuggestion(
        firstTitle = parsed.first_title.take(80),
        firstEffortMinutes = parsed.first_effort_minutes,
        secondTitle = parsed.second_title.take(80),
        secondEffortMinutes = parsed.second_effort_minutes,
    )
}

private inline fun <reified T> decodeOrNull(response: String): T? =
    extractJson(response)?.let { json -> runCatching { gemmaJson.decodeFromString<T>(json) }.getOrNull() }

@Serializable
private data class LlmReschedule(
    val new_deadline: String,
    val reason: String,
)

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
    @ApplicationContext private val context: Context,
    private val modelInstaller: ModelInstaller,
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

        return askGemma(modelFile, context, RESCHEDULE_SYSTEM_INSTRUCTION, userMessage)
            ?.let { parseRescheduleResponse(it, task.deadline, Instant.now()) }
    }

}

internal fun parseRescheduleResponse(response: String, originalDeadline: Instant, now: Instant): RescheduleSuggestion? {
    val parsed = decodeOrNull<LlmReschedule>(response) ?: return null
    val newDeadline = parseModelTimestamp(parsed.new_deadline) ?: return null

    // Must be a real reschedule into a sane future window, not a hallucinated time in the past or
    // absurdly far out. Measured from today for tasks that are already long overdue.
    if (newDeadline.isBefore(now.plusSeconds(60))) return null
    if (newDeadline.isAfter(maxOf(originalDeadline, now).plus(Duration.ofDays(14)))) return null
    if (parsed.reason.isBlank()) return null

    return RescheduleSuggestion(newDeadline = newDeadline, reason = parsed.reason.take(120))
}

@Serializable
private data class LlmSnoozeMinutes(val snooze_minutes: Int)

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
    @ApplicationContext private val context: Context,
    private val modelInstaller: ModelInstaller,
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
        return askGemma(modelFile, context, systemInstruction, userMessage, onlyIfWarm = true)
            ?.let { reply -> decodeOrNull<LlmSnoozeMinutes>(reply) }
            ?.snooze_minutes
            ?.takeIf { it in minMinutes..maxMinutes }
    }
}

@Serializable
private data class LlmClarificationDeadline(val deadline: String)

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
    @ApplicationContext private val context: Context,
    private val modelInstaller: ModelInstaller,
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

        val reply = askGemma(modelFile, context, CLARIFICATION_SYSTEM_INSTRUCTION, userMessage) ?: return null
        val deadline = parseModelTimestamp(decodeOrNull<LlmClarificationDeadline>(reply)?.deadline) ?: return null
        val now = Instant.now()
        return deadline.takeIf { it.isAfter(now.plusSeconds(60)) && it.isBefore(now.plus(Duration.ofDays(30))) }
    }
}

@Singleton
class CompanionKitModelInstaller @Inject constructor(
    @ApplicationContext private val context: Context,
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

    override fun observeState(): Flow<ModelInstallState> = state.asStateFlow()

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
                if (importedCopy.exists() && importedCopy.length() > MODEL_MIN_VALID_SIZE_BYTES) {
                    return@withLock ModelInstallState(
                        availability = ModelAvailability.READY,
                        modelPath = importedCopy.absolutePath,
                        sizeBytes = importedCopy.length(),
                        message = "Imported model ready.",
                    ).also { state.value = it }
                }

                val pushed = pushedModelFile()
                if (!pushed.exists() || pushed.length() <= MODEL_MIN_VALID_SIZE_BYTES) {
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
        return candidate.takeIf { it.exists() && it.length() > MODEL_MIN_VALID_SIZE_BYTES }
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
                    GemmaEngineHolder.reset()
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
        GemmaEngineHolder.reset()
        installMutex.withLock { installedModelFile().delete() }
        // A model pushed to /data/local/tmp is still there and will be used by the next parse, so
        // report what is actually available rather than a "not installed" that isn't true.
        installBundledModelIfAvailable()
    }

    override suspend fun warmUp() {
        val modelFile = resolveReadyModelFile(installBundledModelIfAvailable()) ?: return
        try {
            GemmaEngineHolder.use(modelFile.absolutePath, context) { /* engine creation itself is the point */ }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e.printStackTrace()
        }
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
    abstract fun bindTaskSplitter(impl: DefaultTaskSplitter): TaskSplitter

    @Binds
    abstract fun bindTaskRescheduleAdvisor(impl: DefaultTaskRescheduleAdvisor): TaskRescheduleAdvisor

    @Binds
    abstract fun bindTaskSnoozeAdvisor(impl: DefaultTaskSnoozeAdvisor): TaskSnoozeAdvisor

    @Binds
    abstract fun bindTaskClarificationAdvisor(impl: DefaultTaskClarificationAdvisor): TaskClarificationAdvisor
}
