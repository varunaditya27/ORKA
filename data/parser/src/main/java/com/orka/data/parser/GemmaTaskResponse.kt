package com.orka.data.parser

import com.orka.core.common.UrgencyCalculator
import com.orka.core.model.ClarificationReason
import com.orka.core.model.ParseMode
import com.orka.core.model.PreEventProfile
import com.orka.core.model.PrimitiveType
import com.orka.core.model.TaskCategory
import com.orka.core.model.TaskDraft
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal val gemmaJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    isLenient = true
}

@Serializable
internal data class LlmTaskDraft(
    val primitive_type: String = "TASK",
    val title: String = "",
    val description: String? = null,
    val deadline_timestamp: String? = null,
    val deadline_confidence: Float = 0f,
    val event_start_time: String? = null,
    val event_duration_minutes: Int? = null,
    val pre_event_profile: String? = null,
    val clarification_needed: Boolean = false,
    val clarification_reason: String? = null,
    val temporal_expression_raw: String? = null,
    val category: String = "OTHER",
    val estimated_effort_minutes: Int = 30,
)

/**
 * Turns the model's reply into drafts the rest of the app can rely on, or null if it isn't usable
 * (the caller then falls back to the regex parser).
 *
 * A small model gets details wrong in ways that used to leave the user stuck on a draft that could
 * be neither confirmed nor corrected, so every accepted draft here satisfies one of two states: it
 * has a future time, or it asks for clarification with a reason the UI has a question for.
 */
internal fun parseGemmaTaskResponse(response: String, rawInput: String, now: Instant): List<TaskDraft>? {
    val json = extractJson(response) ?: return null
    val parsed = try {
        if (json.startsWith("[")) {
            gemmaJson.decodeFromString<List<LlmTaskDraft>>(json)
        } else {
            listOf(gemmaJson.decodeFromString<LlmTaskDraft>(json))
        }
    } catch (_: SerializationException) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (parsed.isEmpty() || parsed.any { it.title.isBlank() }) return null

    val drafts = parsed.map { it.toTaskDraft(rawInput, now) }
    val linkId = if (drafts.size > 1) UUID.randomUUID().toString() else null
    // The sheet resolves all linked drafts with one answer, so one open question is everyone's.
    val sharedReason = drafts.firstNotNullOfOrNull { it.clarificationReason }
    return drafts.map {
        it.copy(linkedEntityId = linkId, clarificationNeeded = sharedReason != null, clarificationReason = sharedReason)
    }
}

private fun LlmTaskDraft.toTaskDraft(rawInput: String, now: Instant): TaskDraft {
    val type = enumOrNull<PrimitiveType>(primitive_type) ?: PrimitiveType.TASK
    val statedDeadline = parseModelTimestamp(deadline_timestamp)
    val statedStart = parseModelTimestamp(event_start_time)
    // For an event both fields mean the same moment, and models often fill in only one of them.
    val anchor = if (type == PrimitiveType.TASK) statedDeadline ?: statedStart else statedStart ?: statedDeadline
    val reason = when {
        clarification_needed -> enumOrNull<ClarificationReason>(clarification_reason) ?: ClarificationReason.NO_DEADLINE_DETECTED
        anchor == null -> ClarificationReason.NO_DEADLINE_DETECTED
        !anchor.isAfter(now) -> ClarificationReason.DATE_IN_PAST
        else -> null
    }
    val confidence = if (deadline_confidence.isNaN()) 0f else deadline_confidence.coerceIn(0f, 1f)
    val effort = estimated_effort_minutes.takeIf { it > 0 }?.coerceAtMost(MAX_EFFORT_MINUTES) ?: 30

    return TaskDraft(
        rawInput = rawInput,
        title = title.trim().take(80),
        description = description ?: rawInput,
        deadline = anchor,
        deadlineConfidence = confidence,
        primitiveType = type,
        eventStartTime = anchor.takeIf { type != PrimitiveType.TASK },
        eventDurationMinutes = event_duration_minutes?.takeIf { it in 1..24 * 60 },
        preEventProfile = if (type == PrimitiveType.TASK) null else enumOrNull<PreEventProfile>(pre_event_profile),
        clarificationNeeded = reason != null,
        clarificationReason = reason,
        resolvedTimezone = IST_ZONE_ID.id,
        temporalExpressionRaw = temporal_expression_raw,
        category = enumOrNull<TaskCategory>(category) ?: TaskCategory.OTHER,
        estimatedEffortMinutes = effort,
        urgencyScore = anchor?.let { UrgencyCalculator.urgencyScore(it, now, effort) } ?: 1f,
        lowConfidenceFields = buildSet {
            if (confidence < 0.75f) add("deadline")
            if (title.trim().length < 6) add("title")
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

/** Accepts the requested offset form, and a bare local time (read as IST) if the offset is missing. */
internal fun parseModelTimestamp(value: String?): Instant? {
    val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(text.replace(' ', 'T')).atZone(IST_ZONE_ID).toInstant() }.getOrNull()
}

/** The first complete JSON object or array in [text], ignoring code fences and chatter around it. */
internal fun extractJson(text: String): String? {
    val start = text.indexOfFirst { it == '{' || it == '[' }
    if (start < 0) return null
    var depth = 0
    var inString = false
    var escaped = false
    for (i in start until text.length) {
        val c = text[i]
        when {
            escaped -> escaped = false
            inString -> if (c == '\\') escaped = true else if (c == '"') inString = false
            c == '"' -> inString = true
            c == '{' || c == '[' -> depth++
            c == '}' || c == ']' -> if (--depth == 0) return text.substring(start, i + 1)
        }
    }
    return null
}
