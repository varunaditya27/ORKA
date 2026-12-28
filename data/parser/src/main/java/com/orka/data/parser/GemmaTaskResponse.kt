package com.orka.data.parser

import com.orka.core.common.UrgencyCalculator
import com.orka.core.model.ClarificationReason
import com.orka.core.model.ParseMode
import com.orka.core.model.PreEventProfile
import com.orka.core.model.PrimitiveType
import com.orka.core.model.TaskCategory
import com.orka.core.model.TaskDraft
import com.orka.core.model.isPreparationAndEvent
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** More than this from one sentence is a model repeating itself. */
private const val MAX_DRAFTS = 5

/**
 * Turns the model's reply into drafts the rest of the app can rely on, or null if it isn't usable
 * (the caller then falls back to the regex parser).
 *
 * A small model gets details wrong in ways that used to leave the user stuck on a draft that could
 * be neither confirmed nor corrected, so every accepted draft here satisfies one of two states: it
 * has a future time, or it asks for clarification with a reason the UI has a question for.
 */
internal fun parseGemmaTaskResponse(response: String, rawInput: String, now: Instant): List<TaskDraft>? {
    val answers = jsonIn(response).map(::taskObjects).firstOrNull { it.isNotEmpty() } ?: return null
    val drafts = answers.take(MAX_DRAFTS).map { it.toTaskDraft(rawInput, now) }
        .distinctBy { Triple(it.primitiveType, it.title.lowercase(Locale.ROOT), it.deadline) }
    if (!drafts.isPreparationAndEvent()) return drafts

    // One moment, two sides of it: they share a link, and any open question about the time.
    val linkId = UUID.randomUUID().toString()
    val sharedReason = drafts.firstNotNullOfOrNull { it.clarificationReason }
    return drafts.map {
        it.copy(linkedEntityId = linkId, clarificationNeeded = sharedReason != null, clarificationReason = sharedReason)
    }
}

/** The objects in [json] that describe a task, also when they are wrapped in {"tasks": [...]}. */
private fun taskObjects(json: JsonElement): List<JsonObject> = when (json) {
    is JsonArray -> json.filterIsInstance<JsonObject>().takeIf { all -> all.isNotEmpty() && all.all { it.text("title") != null } }.orEmpty()
    is JsonObject -> if (json.text("title") != null) listOf(json) else json.values.firstNotNullOfOrNull { value -> taskObjects(value).ifEmpty { null } }.orEmpty()
    else -> emptyList()
}

private fun JsonObject.toTaskDraft(rawInput: String, now: Instant): TaskDraft {
    val type = enumOrNull<PrimitiveType>(text("primitive_type")) ?: PrimitiveType.TASK
    val statedDeadline = parseModelTimestamp(text("deadline_timestamp"))
    val statedStart = parseModelTimestamp(text("event_start_time"))
    // For an event both fields mean the same moment, and models often fill in only one of them.
    val anchor = if (type == PrimitiveType.TASK) statedDeadline ?: statedStart else statedStart ?: statedDeadline
    val statedReason = enumOrNull<ClarificationReason>(text("clarification_reason"))
    val reason = when {
        text("clarification_needed") == "true" -> statedReason ?: ClarificationReason.NO_DEADLINE_DETECTED
        anchor == null -> statedReason ?: ClarificationReason.NO_DEADLINE_DETECTED
        !anchor.isAfter(now) -> ClarificationReason.DATE_IN_PAST
        // A time and a reason for not having one: the time is checked against the sentence anyway.
        else -> null
    }
    val confidence = number("deadline_confidence")?.toFloat()?.takeUnless { it.isNaN() }?.coerceIn(0f, 1f) ?: 0f
    val effort = wholeNumber("estimated_effort_minutes")?.takeIf { it > 0 }?.coerceAtMost(MAX_EFFORT_MINUTES) ?: 30
    val title = text("title").orEmpty()

    return TaskDraft(
        rawInput = rawInput,
        title = title.take(80).trim(),
        description = text("description") ?: rawInput,
        deadline = anchor,
        deadlineConfidence = confidence,
        primitiveType = type,
        eventStartTime = anchor.takeIf { type != PrimitiveType.TASK },
        eventDurationMinutes = wholeNumber("event_duration_minutes")?.takeIf { type != PrimitiveType.TASK && it in 1..24 * 60 },
        preEventProfile = if (type == PrimitiveType.TASK) null else enumOrNull<PreEventProfile>(text("pre_event_profile")),
        clarificationNeeded = reason != null,
        clarificationReason = reason,
        resolvedTimezone = IST_ZONE_ID.id,
        temporalExpressionRaw = text("temporal_expression_raw"),
        category = enumOrNull<TaskCategory>(text("category")) ?: TaskCategory.OTHER,
        estimatedEffortMinutes = effort,
        urgencyScore = anchor?.let { UrgencyCalculator.urgencyScore(it, now, effort) } ?: 1f,
        lowConfidenceFields = buildSet {
            if (confidence < 0.75f) add("deadline")
            if (title.length < 6) add("title")
        },
        parseMode = ParseMode.GEMMA,
    )
}

/**
 * Small models are good at what a sentence means and poor at calendar arithmetic. When the regex
 * parser read a time with confidence and the model landed somewhere else, the field is flagged so
 * the user looks at it before confirming; neither reading is silently preferred.
 */
internal fun flagTimeDisagreement(drafts: List<TaskDraft>, reference: TaskDraft): List<TaskDraft> {
    val expected = reference.deadline
    // Several separate things have times of their own, and the regex parser only reads one.
    if (drafts.size > 1 && !drafts.isPreparationAndEvent()) return drafts
    if (expected == null || reference.clarificationNeeded || reference.deadlineConfidence < 0.85f) return drafts
    return drafts.map { draft ->
        val actual = draft.deadline
        if (actual == null || draft.clarificationNeeded || Duration.between(expected, actual).abs() < Duration.ofMinutes(1)) {
            draft
        } else {
            draft.copy(
                deadlineConfidence = minOf(draft.deadlineConfidence, 0.5f),
                lowConfidenceFields = draft.lowConfidenceFields + "deadline",
            )
        }
    }
}

private const val MAX_EFFORT_MINUTES = 7 * 24 * 60

/** The prompt asks for snake_case reasons and upper-case types; the model mixes the two freely. */
private inline fun <reified T : Enum<T>> enumOrNull(value: String?): T? {
    val normalized = value?.trim()?.uppercase(Locale.ROOT)?.replace(' ', '_')?.replace('-', '_') ?: return null
    return enumValues<T>().firstOrNull { it.name == normalized }
}

private val OFFSET_WITHOUT_COLON = Regex("""([+-]\d{2})(\d{2})$""")

/**
 * Accepts the requested offset form and what models write instead: no offset, no colon in it, or a
 * "Z" stuck onto the local time they were asked for. ORKA only ever talks about IST, so all of
 * those are read as IST. A date alone means the end of that day.
 */
internal fun parseModelTimestamp(value: String?): Instant? {
    val text = value?.trim()?.replace(' ', 'T')?.replace(OFFSET_WITHOUT_COLON, "$1:$2") ?: return null
    val local = text.removeSuffix("Z").removeSuffix("+00:00")
    return runCatching { LocalDateTime.parse(local).atZone(IST_ZONE_ID).toInstant() }.getOrNull()
        ?: runCatching { ZonedDateTime.parse(text).toInstant() }.getOrNull()
        ?: runCatching { LocalDate.parse(text).atTime(23, 59).atZone(IST_ZONE_ID).toInstant() }.getOrNull()
}
