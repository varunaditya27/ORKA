package com.orka.data.parser

import com.orka.core.common.UrgencyCalculator
import com.orka.core.model.ClarificationReason
import com.orka.core.model.ParseMode
import com.orka.core.model.PreEventProfile
import com.orka.core.model.PrimitiveType
import com.orka.core.model.TaskCategory
import com.orka.core.model.TaskDraft
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import java.util.UUID

/**
 * Deterministic parser used whenever the on-device model isn't available, and as a cross-check on
 * the dates the model returns.
 *
 * Two rules keep it predictable:
 *  - keywords match whole words ("bus" is not in "business");
 *  - the most specific expression wins: a calendar date beats a weekday, a clock time beats a day
 *    part, and a day attached to "by"/"on" beats one that merely appears in the sentence.
 */
internal object FallbackTaskParser {
    fun parse(rawInput: String, now: ZonedDateTime): List<TaskDraft> {
        val normalized = rawInput.trim()
        val lower = normalized.lowercase(Locale.ROOT)
        val nowIst = now.withZoneSameInstant(IST_ZONE_ID)
        val primitiveType = classifyPrimitiveType(lower)
        val preEventProfile = inferPreEventProfile(lower, primitiveType)
        val temporal = resolveTemporalExpression(lower, nowIst, primitiveType)
        val effort = inferEffort(lower)
        val needsClarification = temporal.clarificationReason != null

        val baseDraft = TaskDraft(
            rawInput = normalized,
            title = inferTitle(normalized),
            description = normalized,
            // Kept even when clarification is needed (e.g. a time that has passed): the sheet offers
            // "same time tomorrow", which it can only do if it knows the time. The validator still
            // blocks confirmation until the user has chosen.
            deadline = temporal.resolved?.toInstant(),
            deadlineConfidence = if (needsClarification) 0f else temporal.confidence,
            primitiveType = primitiveType,
            eventStartTime = temporal.resolved?.toInstant().takeIf { primitiveType != PrimitiveType.TASK },
            eventDurationMinutes = inferEventDurationMinutes(lower, preEventProfile),
            preEventProfile = preEventProfile,
            clarificationNeeded = needsClarification,
            clarificationReason = temporal.clarificationReason,
            resolvedTimezone = IST_ZONE_ID.id,
            temporalExpressionRaw = temporal.raw,
            category = inferCategory(lower),
            estimatedEffortMinutes = effort,
            urgencyScore = temporal.resolved
                ?.let { UrgencyCalculator.urgencyScore(it.toInstant(), nowIst.toInstant(), effort) } ?: 1f,
            lowConfidenceFields = buildSet {
                if (temporal.lowConfidence) add("deadline")
                if (normalized.length < 6) add("title")
            },
            parseMode = ParseMode.FALLBACK,
        )

        if (primitiveType != PrimitiveType.DERIVED_TASK_EVENT || needsClarification) return listOf(baseDraft)

        val linkId = UUID.randomUUID().toString()
        return listOf(
            baseDraft.copy(
                primitiveType = PrimitiveType.TASK,
                linkedEntityId = linkId,
                preEventProfile = null,
                eventStartTime = null,
                eventDurationMinutes = null,
            ),
            baseDraft.copy(
                primitiveType = PrimitiveType.EVENT,
                linkedEntityId = linkId,
                title = inferDerivedEventTitle(normalized),
            ),
        )
    }

    // ------------------------------------------------------------------ what kind of thing is it

    private val PREPARATION = words("prepare", "preparing", "study", "studying", "rehearse", "rehearsing", "practice", "practise", "practicing", "revise")
    private val EVENT = words(
        "meeting", "appointment", "interview", "standup", "call", "flight", "train", "bus", "exam", "quiz", "viva", "doctor", "dentist",
    )
    private val FOR = Regex("""\bfor\b""")

    // "Submit exam form", "book train tickets", "send meeting notes": the noun names an event, but
    // the sentence asks for a piece of work with a deadline.
    private val DELIVERABLE_VERB = Regex(
        """^(?:please\s+)?(?:submit|send|finish|complete|book|buy|pay|write|fill|email|mail|reply|upload|review|draft|print|apply|register|schedule|cancel|confirm|renew|download|make|create|update)\b""",
    )

    private fun classifyPrimitiveType(input: String): PrimitiveType {
        val hasEvent = EVENT.containsMatchIn(input)
        return when {
            hasEvent && PREPARATION.containsMatchIn(input) && FOR.containsMatchIn(input) -> PrimitiveType.DERIVED_TASK_EVENT
            hasEvent && !DELIVERABLE_VERB.containsMatchIn(input) -> PrimitiveType.EVENT
            else -> PrimitiveType.TASK
        }
    }

    private val PROFILE_WORDS = listOf(
        PreEventProfile.EXAM to words("exam", "test", "quiz", "viva", "assessment", "evaluation"),
        PreEventProfile.APPOINTMENT to words("appointment", "doctor", "dentist", "hospital", "clinic", "consultation"),
        PreEventProfile.TRAVEL to words("flight", "train", "bus", "cab", "pickup", "departure", "airport", "station"),
        PreEventProfile.DEADLINE_EVENT to words("portal", "cutoff", "closes", "closure", "registration", "deadline"),
        PreEventProfile.CALL to words("call", "phone", "ring", "buzz"),
    )

    private fun inferPreEventProfile(input: String, type: PrimitiveType): PreEventProfile? = when (type) {
        PrimitiveType.TASK -> null
        else -> PROFILE_WORDS.firstOrNull { (_, regex) -> regex.containsMatchIn(input) }?.first ?: PreEventProfile.MEETING
    }

    private val CATEGORY_WORDS = listOf(
        TaskCategory.ACADEMIC to words("assignment", "exam", "professor", "class", "semester", "lecture", "homework", "quiz", "viva", "lab", "study", "thesis", "tutorial", "college"),
        TaskCategory.PROFESSIONAL to words("client", "report", "meeting", "internship", "review", "invoice"),
        TaskCategory.CLUB to words("club", "event", "committee", "budget"),
        TaskCategory.HEALTH to words("gym", "doctor", "dentist", "workout", "medication"),
        TaskCategory.FINANCIAL to words("bank", "bill", "rent", "payment", "emi", "fee"),
        TaskCategory.PERSONAL to words("mom", "dad", "home", "call", "personal"),
    )

    private fun inferCategory(input: String): TaskCategory =
        CATEGORY_WORDS.firstOrNull { (_, regex) -> regex.containsMatchIn(input) }?.first ?: TaskCategory.OTHER

    private val EFFORT_WORDS = listOf(
        20 to words("quick", "call", "reply", "email"),
        120 to words("report", "assignment", "prepare", "presentation"),
        180 to words("budget", "proposal", "research"),
    )

    private fun inferEffort(input: String): Int =
        EFFORT_WORDS.firstOrNull { (_, regex) -> regex.containsMatchIn(input) }?.first ?: 45

    private val LENGTH = Regex("""\b(\d{1,3})[\s\-]*(hours?|hrs?|minutes?|mins?)\b""")

    private fun inferEventDurationMinutes(input: String, profile: PreEventProfile?): Int? {
        // "in 10 minutes" says when it starts, not how long it lasts.
        LENGTH.find(DURATION.replace(input, " "))?.let { match ->
            val amount = match.groupValues[1].toInt()
            val minutes = if (match.groupValues[2].startsWith("h")) amount * 60 else amount
            if (minutes in 1..24 * 60) return minutes
        }
        return when (profile) {
            PreEventProfile.APPOINTMENT -> 30
            PreEventProfile.EXAM -> 180
            PreEventProfile.CALL -> 15
            PreEventProfile.MEETING -> 60
            else -> null
        }
    }

    // ----------------------------------------------------------------------------------- titles

    private fun inferTitle(input: String): String =
        TRAILING_TIME_PHRASE.replace(input, "").trim().trimEnd(',', '-', ':').take(80).trim().ifBlank { "Untitled task" }

    private fun inferDerivedEventTitle(input: String): String {
        val title = inferTitle(input)
        return FOR.findAll(title.lowercase(Locale.ROOT))
            .map { title.substring(it.range.last + 1).trim() }
            .firstOrNull { it.isNotBlank() && !it.first().isDigit() }
            ?.removePrefix("the ")
            ?.replaceFirstChar(Char::titlecase)
            ?: title
    }

    // ------------------------------------------------------------------------------------- time

    internal data class Temporal(
        val resolved: ZonedDateTime? = null,
        val confidence: Float = 0f,
        val clarificationReason: ClarificationReason? = null,
        val raw: String? = null,
        val lowConfidence: Boolean = false,
    )

    private data class DateMatch(
        val date: LocalDate,
        val raw: String,
        val confidence: Float,
        val inferred: Boolean = false,
        val ambiguous: Boolean = false,
        // A bare weekday can mean next week's once today's slot has gone; a calendar date can't.
        val rollsWeekly: Boolean = false,
        val defaultTime: LocalTime? = null,
    )

    private data class TimeMatch(
        val time: LocalTime,
        val raw: String,
        val confidence: Float,
        // Said as a clock time, as opposed to derived from "morning" or a default.
        val explicit: Boolean,
        val inferred: Boolean = false,
        val part: DayPart? = null,
    )

    /** [until] is when the part is over, i.e. when "this morning" stops being possible. */
    private enum class DayPart(val default: LocalTime, val until: LocalTime, val regex: Regex) {
        EARLY_MORNING(LocalTime.of(6, 0), LocalTime.NOON, Regex("""\b(?:dawn|early morning)\b""")),
        MID_MORNING(LocalTime.of(10, 30), LocalTime.NOON, Regex("""\bmid[ \-]morning\b""")),
        MORNING(LocalTime.of(9, 0), LocalTime.NOON, Regex("""\bmorning\b""")),
        AFTERNOON(LocalTime.of(14, 0), LocalTime.of(17, 0), Regex("""\bafternoon\b""")),
        EVENING(LocalTime.of(18, 0), LocalTime.of(21, 0), Regex("""\bevening\b""")),
        LATE_NIGHT(LocalTime.of(23, 0), END_OF_DAY, Regex("""\blate night\b""")),
        NIGHT(LocalTime.of(21, 0), END_OF_DAY, Regex("""\b(?:to)?night\b""")),
        ;

        val isMorning get() = this == EARLY_MORNING || this == MID_MORNING || this == MORNING
    }

    private val VAGUE = Regex("""\b(?:soon|later|someday|sometime|eventually)\b""")
    private val NEXT_WEEK = Regex("""\bnext week\b""")

    internal fun resolveTemporalExpression(input: String, now: ZonedDateTime, type: PrimitiveType): Temporal {
        if (INVALID_CLOCK.containsMatchIn(input)) {
            return Temporal(clarificationReason = ClarificationReason.VAGUE_TEMPORAL_EXPRESSION, raw = INVALID_CLOCK.find(input)?.value)
        }

        resolveDuration(input, now, type)?.let { return it }

        val date = resolveDate(input, now.toLocalDate())
        val time = resolveTime(input, now, date?.date)

        if (date == null && time == null) {
            val vague = (VAGUE.find(input) ?: NEXT_WEEK.find(input))?.value
            return Temporal(
                clarificationReason = if (vague != null) {
                    ClarificationReason.VAGUE_TEMPORAL_EXPRESSION
                } else {
                    ClarificationReason.NO_DEADLINE_DETECTED
                },
                raw = vague,
            )
        }

        val raw = listOfNotNull(date?.raw, time?.raw).distinct().joinToString(" ")
        val chosenTime = time?.time ?: date?.defaultTime ?: defaultTime(type)
        // A chain is as strong as its weakest link: a certain "5pm" on a guessed day is a guess.
        var confidence = minOf(date?.confidence ?: 0.95f, time?.confidence ?: 0.7f)
        var lowConfidence = time == null || time.inferred || date?.inferred == true

        if (date?.ambiguous == true) {
            return Temporal(
                resolved = date.date.at(chosenTime),
                clarificationReason = ClarificationReason.AMBIGUOUS_DAY_REFERENCE,
                raw = date.raw,
            )
        }

        if (date == null) {
            val today = now.toLocalDate().at(chosenTime)
            val resolved = if (today.isAfter(now)) today else today.plusDays(1)
            if (resolved == today && today.isBefore(now.plusMinutes(31))) {
                confidence = minOf(confidence, 0.6f)
                lowConfidence = true
            }
            return Temporal(resolved, confidence, raw = raw, lowConfidence = lowConfidence)
        }

        val resolved = date.date.at(chosenTime)
        if (resolved.isAfter(now)) return Temporal(resolved, confidence, raw = raw, lowConfidence = lowConfidence)

        // The moment has passed. If only the day was said, there is usually still room left in it.
        val isToday = date.date == now.toLocalDate()
        val part = time?.part
        val lastChance = date.date.at(part?.until ?: END_OF_DAY)
        return when {
            isToday && time?.explicit != true && lastChance.isAfter(now.plusMinutes(10)) ->
                Temporal(lastChance, minOf(confidence, 0.6f), raw = raw, lowConfidence = true)

            isToday && time?.explicit != true && (part?.isMorning == true || part == DayPart.AFTERNOON) ->
                Temporal(clarificationReason = ClarificationReason.MORNING_PASSED, raw = part.name.lowercase(Locale.ROOT).replace('_', ' '))

            isToday && time?.explicit != true && part == DayPart.EVENING && now.toLocalTime() < LocalTime.of(23, 30) ->
                Temporal(date.date.at(END_OF_DAY), minOf(confidence, 0.6f), raw = raw, lowConfidence = true)

            date.rollsWeekly -> Temporal(resolved.plusWeeks(1), minOf(confidence, 0.7f), raw = raw, lowConfidence = true)

            else -> Temporal(resolved, clarificationReason = ClarificationReason.DATE_IN_PAST, raw = raw)
        }
    }

    private fun LocalDate.at(time: LocalTime): ZonedDateTime = ZonedDateTime.of(this, time, IST_ZONE_ID)

    private fun defaultTime(type: PrimitiveType): LocalTime =
        if (type == PrimitiveType.TASK) LocalTime.of(17, 0) else LocalTime.of(9, 0)

    // --- "in 3 days", "within 2 hours", "in half an hour"

    private const val NUMBER_WORD = "an?|one|two|three|four|five|six|seven|eight|nine|ten"
    private val NUMBER_VALUES = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
    private val DURATION = Regex(
        """\b(?:in|within)\s+(?:(half an hour)|(\d{1,5}|$NUMBER_WORD)\s*(minutes?|mins?|hours?|hrs?|days?|weeks?|months?))\b""",
    )

    private fun resolveDuration(input: String, now: ZonedDateTime, type: PrimitiveType): Temporal? {
        val match = DURATION.find(input) ?: return null
        if (match.groupValues[1].isNotEmpty()) return Temporal(now.plusMinutes(30), 0.95f, raw = match.value)

        val amount = match.groupValues[2].let { it.toLongOrNull() ?: (NUMBER_VALUES.indexOf(it) + 1L).coerceAtLeast(1) }
        val unit = match.groupValues[3]
        val exact = when {
            unit.startsWith("min") -> now.plusMinutes(amount)
            unit.startsWith("h") -> now.plusHours(amount)
            else -> null
        }
        if (exact != null) {
            return if (exact.isAfter(now)) {
                Temporal(exact, 0.95f, raw = match.value)
            } else {
                Temporal(exact, clarificationReason = ClarificationReason.DATE_IN_PAST, raw = match.value)
            }
        }

        val today = now.toLocalDate()
        val date = when {
            unit.startsWith("day") -> today.plusDays(amount)
            unit.startsWith("week") -> today.plusWeeks(amount)
            else -> today.plusMonths(amount)
        }
        if (date.isAfter(today.plusYears(5))) {
            return Temporal(clarificationReason = ClarificationReason.VAGUE_TEMPORAL_EXPRESSION, raw = match.value)
        }
        val time = resolveTime(DURATION.replace(input, " "), now, date)
        val resolved = date.at(time?.time ?: defaultTime(type).coerceAtLeast(LocalTime.of(17, 0)))
        val raw = listOfNotNull(match.value, time?.raw).joinToString(" ")
        return if (resolved.isAfter(now)) {
            Temporal(resolved, if (time?.explicit == true) 0.95f else 0.85f, raw = raw, lowConfidence = time?.explicit != true)
        } else {
            Temporal(resolved, clarificationReason = ClarificationReason.DATE_IN_PAST, raw = raw)
        }
    }

    // --- dates

    private const val MONTHS =
        "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?"
    private const val YEAR = """(?:,?\s+(20\d{2}))?"""
    private val NUMERIC_DATE = Regex("""\b(\d{1,2})/(\d{1,2})(?:/(\d{4}|\d{2}))?\b(?!/)""")
    private val DAY_MONTH = Regex("""\b(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?($MONTHS)\b$YEAR""")
    private val MONTH_DAY = Regex("""\b($MONTHS)\s+(\d{1,2})(?:st|nd|rd|th)?\b$YEAR""")

    private const val FULL_DAYS = "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
    // Safe anywhere; "mon", "wed", "sat" and "sun" double as ordinary words, so those need a lead-in.
    private const val SAFE_SHORT_DAYS = "tues?|thu(?:rs?)?|fri"
    private const val LEAD_IN = "by|before|on|due|until|till"
    private val WEEKDAY = Regex(
        """\b(?:($LEAD_IN)\s+)?(?:(this|next|coming)\s+)?($FULL_DAYS|$SAFE_SHORT_DAYS)\b(?!['’]s)""" +
            """|\b(?:($LEAD_IN)\s+(?:(this|next|coming)\s+)?|(this|next|coming)\s+)(mon|wed|sat|sun)\b""",
    )
    private val DAY_AFTER_TOMORROW = Regex("""\bday after (?:tomorrow|tmrw|tmr)\b""")
    private val TOMORROW = Regex("""\b(?:tomorrow|tmrw|tmr)\b(?!['’]s)""")
    private val TODAY = Regex("""\b(?:today|tonight|this (?:morning|afternoon|evening))\b(?!['’]s)""")
    private val WEEKEND = Regex("""\bthis week\b|\b(?:this |the )?weekend\b""")

    private data class WeekdayMatch(val day: DayOfWeek, val modifier: String, val attached: Boolean, val raw: String)

    private fun resolveDate(input: String, today: LocalDate): DateMatch? {
        resolveCalendarDate(input, today)?.let { return it }

        val weekday = findWeekday(input)
        if (weekday != null && weekday.attached) return resolveWeekday(weekday, today)

        DAY_AFTER_TOMORROW.find(input)?.let { return DateMatch(today.plusDays(2), it.value, 0.95f) }
        TOMORROW.find(input)?.let { return DateMatch(today.plusDays(1), it.value, 0.95f) }
        TODAY.find(input)?.let { return DateMatch(today, it.value, 0.95f) }
        if (weekday != null) return resolveWeekday(weekday, today)
        WEEKEND.find(input)?.let {
            return DateMatch(
                today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)), it.value.trim(), 0.8f,
                inferred = true, defaultTime = END_OF_DAY,
            )
        }
        return null
    }

    private fun resolveCalendarDate(input: String, today: LocalDate): DateMatch? {
        val (match, day, month, year) = NUMERIC_DATE.find(input)?.takeIf { it.value != "24/7" }?.let {
            CalendarParts(it, it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3])
        } ?: DAY_MONTH.find(input)?.let {
            CalendarParts(it, it.groupValues[1].toInt(), monthNumber(it.groupValues[2]), it.groupValues[3])
        } ?: MONTH_DAY.find(input)?.let {
            CalendarParts(it, it.groupValues[2].toInt(), monthNumber(it.groupValues[1]), it.groupValues[3])
        } ?: return null

        val explicitYear = year.toIntOrNull()?.let { if (it < 100) it + 2000 else it }
        // Without a year it means the next time that date comes round (29 Feb may be years away).
        val years = if (explicitYear != null) listOf(explicitYear) else (today.year..today.year + 8).toList()
        val date = years.firstNotNullOfOrNull { candidate ->
            runCatching { LocalDate.of(candidate, month, day) }.getOrNull()
                ?.takeIf { explicitYear != null || !it.isBefore(today) }
        } ?: return null
        return DateMatch(date, match.value, 0.95f)
    }

    private data class CalendarParts(val match: MatchResult, val day: Int, val month: Int, val year: String)

    private fun monthNumber(token: String): Int =
        Month.entries.first { it.name.startsWith(token.take(3), ignoreCase = true) }.value

    private fun findWeekday(input: String): WeekdayMatch? {
        val nextWeek = NEXT_WEEK.containsMatchIn(input)
        val matches = WEEKDAY.findAll(input).map { match ->
            val g = match.groupValues
            val token = g[3].ifEmpty { g[7] }
            val modifier = g[2].ifEmpty { g[5] }.ifEmpty { g[6] }
            WeekdayMatch(
                day = DayOfWeek.entries.first { it.name.startsWith(token.take(3), ignoreCase = true) },
                modifier = if (nextWeek && modifier.isEmpty()) "next" else modifier,
                attached = g[1].isNotEmpty() || g[4].isNotEmpty(),
                raw = listOf(modifier, token).filter { it.isNotEmpty() }.joinToString(" "),
            )
        }.toList()
        return matches.firstOrNull { it.attached } ?: matches.firstOrNull { it.modifier.isNotEmpty() } ?: matches.firstOrNull()
    }

    private fun resolveWeekday(match: WeekdayMatch, today: LocalDate): DateMatch {
        val upcoming = today.with(TemporalAdjusters.nextOrSame(match.day))
        return when (match.modifier) {
            // Indian English: "next Friday" is the Friday of next week, never the coming one.
            "next" -> DateMatch(
                today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(1)
                    .with(TemporalAdjusters.nextOrSame(match.day)),
                match.raw, 0.9f,
            )
            "this" -> DateMatch(upcoming, match.raw, 0.85f, inferred = true, ambiguous = match.day < today.dayOfWeek)
            // "Friday" is only in doubt when said on a Friday.
            else -> {
                val isToday = upcoming == today
                DateMatch(upcoming, match.raw, if (isToday) 0.7f else 0.9f, inferred = isToday, rollsWeekly = true)
            }
        }
    }

    // --- clock times

    private const val CLOCK = """(\d{1,2})(?:[:.](\d{2}))?"""
    private const val MERIDIEM = """(a|p)\.?m\b\.?"""
    private val CLOCK_WITH_MERIDIEM = Regex("""\b$CLOCK\s*$MERIDIEM""")
    private val CLOCK_WITH_MINUTES = Regex("""\b(\d{1,2}):(\d{2})\b""")
    // A lone number is a time only after "at"/"by"/... and only if what follows couldn't make it a
    // quantity or a date: "by 15 april", "at 3 places" and "by 4/5" are not clock times.
    private val BARE_HOUR = Regex(
        """\b(?:at|by|before|around|till|until)\s+(\d{1,2})\b(?=\s*(?:$|[,;!?)]|\.(?!\d)|o['’]?clock|(?:sharp|ist|today|tomorrow|tmrw|tonight|on|in|at|by|this|next|for|with|and|or|to|from|day|morning|afternoon|evening|night|$FULL_DAYS|$SAFE_SHORT_DAYS)\b))""",
    )
    private val INVALID_CLOCK = Regex("""\b(?:\d{1,2}:[6-9]\d|(?:2[4-9]|[3-9]\d):\d{2}|(?:2[4-9]|[3-9]\d)\s*[ap]\.?m)\b""")
    private val END_OF_DAY_WORDS = Regex("""\b(?:eod|end of (?:the )?day|midnight)\b""")
    private val NOON = Regex("""\b(?:noon|midday)\b""")
    private val MORNING_CONTEXT = words("morning", "subah", "class", "lecture", "gym", "breakfast", "standup")
    private val EVENING_CONTEXT = words("dinner", "party", "movie", "raat", "shaam")

    private fun resolveTime(input: String, now: ZonedDateTime, date: LocalDate?): TimeMatch? {
        val part = DayPart.entries.firstOrNull { it.regex.containsMatchIn(input) }

        CLOCK_WITH_MERIDIEM.find(input)?.let { match ->
            val hour = match.groupValues[1].toInt()
            val hour24 = when {
                hour > 12 -> hour
                match.groupValues[3] == "a" -> hour % 12
                else -> hour % 12 + 12
            }
            return TimeMatch(LocalTime.of(hour24, minuteOf(match)), match.value.trim(), 0.95f, explicit = true)
        }
        END_OF_DAY_WORDS.find(input)?.let { return TimeMatch(END_OF_DAY, it.value, 0.92f, explicit = true) }
        NOON.find(input)?.let { return TimeMatch(LocalTime.NOON, it.value, 0.95f, explicit = true) }

        (CLOCK_WITH_MINUTES.find(input) ?: BARE_HOUR.find(input))?.let { match ->
            val hour = match.groupValues[1].toInt()
            if (hour > 23) return@let
            val minute = minuteOf(match)
            if (hour == 0 || hour > 12) return TimeMatch(LocalTime.of(hour, minute), match.value, 0.95f, explicit = true)
            if (part != null) {
                return TimeMatch(withDayPart(hour, minute, part), match.value, 0.9f, explicit = true)
            }
            return TimeMatch(inferHalfOfDay(hour, minute, input, now, date), match.value, 0.65f, explicit = true, inferred = true)
        }

        return part?.let {
            TimeMatch(it.default, it.name.lowercase(Locale.ROOT).replace('_', ' '), 0.7f, explicit = false, inferred = true, part = it)
        }
    }

    private fun minuteOf(match: MatchResult): Int = match.groupValues.getOrNull(2)?.toIntOrNull() ?: 0

    private fun withDayPart(hour: Int, minute: Int, part: DayPart): LocalTime = when {
        part.isMorning -> LocalTime.of(hour % 12, minute)
        part == DayPart.AFTERNOON || part == DayPart.EVENING -> LocalTime.of(hour % 12 + 12, minute)
        hour == 12 -> END_OF_DAY
        // "at 2 at night" is 2 AM; "at 9 tonight" is 9 PM.
        hour <= 4 -> LocalTime.of(hour, minute)
        else -> LocalTime.of(hour + 12, minute)
    }

    /** 1-6 is afternoon, 12 is noon; 7-11 takes context, then whichever comes next today. */
    private fun inferHalfOfDay(hour: Int, minute: Int, input: String, now: ZonedDateTime, date: LocalDate?): LocalTime {
        val am = LocalTime.of(hour % 12, minute)
        val pm = LocalTime.of(hour % 12 + 12, minute)
        val today = now.toLocalDate()
        return when {
            MORNING_CONTEXT.containsMatchIn(input) -> if (hour == 12) pm else am
            hour == 12 || hour <= 6 -> pm
            EVENING_CONTEXT.containsMatchIn(input) -> pm
            date != null && date != today -> am
            today.at(am).isAfter(now) -> am
            today.at(pm).isAfter(now) -> pm
            else -> am
        }
    }

    // --- the time phrase at the end of the sentence, removed from titles

    private const val DAY_PART_WORDS = "early morning|mid[- ]morning|morning|afternoon|evening|late night|night"
    private const val ANY_DAY = "$FULL_DAYS|$SAFE_SHORT_DAYS|mon|wed|sat|sun"
    private val TRAILING_TIME_PHRASE = Regex(
        """(?:[\s,]+(?:(?:by|before|at|on|due|till|until|around|from)\s+(?:the\s+)?)?(?:""" +
            """day after (?:tomorrow|tmrw|tmr)|(?:tomorrow|tmrw|tmr|today|$FULL_DAYS)(?:\s+(?:$DAY_PART_WORDS))?""" +
            """|(?:this|next|coming)\s+(?:$ANY_DAY|week|weekend)|(?:this|in the)\s+(?:$DAY_PART_WORDS)""" +
            """|(?<=\b(?:by|before|on|due|till|until)\s)(?:$ANY_DAY)|tonight|noon|midday|midnight|eod|end of (?:the )?day""" +
            """|\d{1,2}(?:[:.]\d{2})?\s*[ap]\.?m\.?|\d{1,2}:\d{2}|(?<=\b(?:at|by|before|around|till|until)\s)\d{1,2}(?:\s*o['’]?clock)?""" +
            """|\d{1,2}/\d{1,2}(?:/\d{2,4})?|\d{1,2}(?:st|nd|rd|th)?\s+(?:of\s+)?(?:$MONTHS)(?:,?\s+20\d{2})?""" +
            """|(?:$MONTHS)\s+\d{1,2}(?:st|nd|rd|th)?(?:,?\s+20\d{2})?""" +
            """|(?:in|within)\s+(?:half an hour|(?:\d{1,5}|$NUMBER_WORD)\s*(?:minutes?|mins?|hours?|hrs?|days?|weeks?|months?))""" +
            """|for\s+\d{1,3}\s*(?:hours?|hrs?|minutes?|mins?)|soon|later|eventually|someday|sharp|ist""" +
            """))+[\s.!]*$""",
        RegexOption.IGNORE_CASE,
    )

    /** Whole-word matcher that also accepts plain plurals. */
    private fun words(vararg options: String): Regex = Regex("""\b(?:${options.joinToString("|")})(?:s|es)?\b""")
}

private val END_OF_DAY: LocalTime = LocalTime.of(23, 59)
