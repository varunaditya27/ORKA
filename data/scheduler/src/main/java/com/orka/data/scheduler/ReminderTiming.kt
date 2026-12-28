package com.orka.data.scheduler

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

internal val IST_ZONE_ID: ZoneId = ZoneId.of("Asia/Kolkata")

private val QUIET_START: LocalTime = LocalTime.of(23, 0)
private val QUIET_END: LocalTime = LocalTime.of(7, 0)
private val MORNING_SLOT: LocalTime = LocalTime.of(7, 30)
private val EVENING_SLOT: LocalTime = LocalTime.of(22, 30)

/** Two alarms closer together than this are one alarm that rings twice. */
internal val MIN_GAP: Duration = Duration.ofMinutes(3)

internal fun Instant.isCloseTo(other: Instant): Boolean = Duration.between(this, other).abs() < MIN_GAP

/**
 * Leaves out whatever comes right after another. Moving reminders out of the night brings them
 * together, seconds apart as often as at exactly the same time. Expects the list in order.
 */
internal fun <T> List<T>.apart(time: (T) -> Instant): List<T> =
    fold(emptyList()) { kept, next -> if (kept.isNotEmpty() && time(kept.last()).isCloseTo(time(next))) kept else kept + next }

internal fun Instant.isInQuietHours(): Boolean {
    val time = atZone(IST_ZONE_ID).toLocalTime()
    return time >= QUIET_START || time < QUIET_END
}

/** 7:30 AM on the morning that ends the quiet period containing this instant. */
internal fun Instant.nextMorningSlot(): Instant {
    val zoned = atZone(IST_ZONE_ID)
    val date = if (zoned.toLocalTime() >= QUIET_START) zoned.toLocalDate().plusDays(1) else zoned.toLocalDate()
    return ZonedDateTime.of(date, MORNING_SLOT, IST_ZONE_ID).toInstant()
}

/** 10:30 PM on the evening before the quiet period containing this instant. */
private fun Instant.previousEveningSlot(): Instant {
    val zoned = atZone(IST_ZONE_ID)
    val date = if (zoned.toLocalTime() >= QUIET_START) zoned.toLocalDate() else zoned.toLocalDate().minusDays(1)
    return ZonedDateTime.of(date, EVENING_SLOT, IST_ZONE_ID).toInstant()
}

/**
 * Moves a task reminder out of the night: to the morning if that still leaves time to act before
 * [deadline], otherwise to the evening before. When neither side is available (someone working at
 * 1 AM towards a 3 AM deadline) the original time stands.
 */
internal fun avoidQuietHours(scheduled: Instant, deadline: Instant, now: Instant): Instant {
    if (!scheduled.isInQuietHours()) return scheduled
    val morning = scheduled.nextMorningSlot()
    if (morning.isBefore(deadline.minus(Duration.ofMinutes(30)))) return morning
    val evening = scheduled.previousEveningSlot()
    return if (evening.isAfter(now)) evening else scheduled
}

/**
 * How long before the deadline the work has to begin to finish comfortably: the estimate plus half
 * again as buffer, never under an hour, rounded up to a quarter hour.
 */
internal fun latestSensibleStart(estimatedEffortMinutes: Int): Duration {
    val buffered = (estimatedEffortMinutes.coerceAtLeast(0) * 3L + 1) / 2
    val rounded = (buffered + 14) / 15 * 15
    return Duration.ofMinutes(rounded.coerceAtLeast(60))
}
