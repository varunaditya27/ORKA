package com.orka.core.common
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class UrgencyTier {
    CALM,
    URGENT,
    CRITICAL,
}

object TimeFormatter {
    private val IST_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
    private val ABSOLUTE_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("EEE, d MMM 'at' h:mm a", Locale.ENGLISH)

    private val DAY_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH)
    private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    fun humanizeDuration(duration: Duration): String {
        val totalMinutes = duration.toMinutes().coerceAtLeast(0)
        val days = totalMinutes / (60 * 24)
        val hours = (totalMinutes % (60 * 24)) / 60
        val minutes = totalMinutes % 60

        return buildList {
            if (days > 0) add("${days}d")
            if (hours > 0) add("${hours}h")
            if (minutes > 0 || isEmpty()) add("${minutes}m")
        }.joinToString(" ")
    }

    /** Formats an absolute instant in ORKA's IST baseline, e.g. "Wed, 2 Apr at 9:00 PM". */
    fun formatInstant(instant: Instant, zoneId: ZoneId = IST_ZONE): String =
        ABSOLUTE_TIME_FORMATTER.format(instant.atZone(zoneId))

    /** "Fri, 1 Jan" */
    fun formatDay(instant: Instant, zoneId: ZoneId = IST_ZONE): String = DAY_FORMATTER.format(instant.atZone(zoneId))

    /** "10:00 AM" */
    fun formatTime(instant: Instant, zoneId: ZoneId = IST_ZONE): String = TIME_FORMATTER.format(instant.atZone(zoneId))
}

object UrgencyCalculator {
    const val OVERDUE_SCORE = 5f

    // Effort may only reorder tasks within the same deadline tier (tiers are 1 apart), so a big
    // task due next month can never outrank a small one due tomorrow.
    private const val MAX_EFFORT_BONUS = 0.9f
    private const val FULL_BONUS_EFFORT_MINUTES = 180f

    /** 1..5, higher is more urgent. Only an overdue task reaches [OVERDUE_SCORE]. */
    fun urgencyScore(deadline: Instant, now: Instant, estimatedEffortMinutes: Int): Float {
        if (deadline.isBefore(now)) return OVERDUE_SCORE
        val hoursRemaining = Duration.between(now, deadline).toHours()
        val deadlineFactor = when {
            hoursRemaining <= 24 -> 4f
            hoursRemaining <= 72 -> 3f
            hoursRemaining <= 120 -> 2f
            else -> 1f
        }
        val effortBonus = (estimatedEffortMinutes / FULL_BONUS_EFFORT_MINUTES).coerceIn(0f, 1f) * MAX_EFFORT_BONUS
        return deadlineFactor + effortBonus
    }

    fun tier(deadline: Instant, now: Instant): UrgencyTier {
        val hoursRemaining = Duration.between(now, deadline).toHours()
        return when {
            hoursRemaining <= 24 -> UrgencyTier.CRITICAL
            hoursRemaining <= 24 * 5 -> UrgencyTier.URGENT
            else -> UrgencyTier.CALM
        }
    }
}

/**
 * Turns a SCREAMING_SNAKE_CASE enum constant into readable text, e.g. `DERIVED_TASK_EVENT` ->
 * "Derived Task Event". Several screens were showing raw enum names (`primitiveType.name`,
 * `category.name`) directly in user-facing text — jarring and inconsistent with the one place
 * that already formatted them nicely (the category pill on task cards).
 */
fun Enum<*>.displayName(): String =
    name.lowercase(Locale.ROOT).split('_').joinToString(" ") { it.replaceFirstChar(Char::titlecase) }
