package com.orka.data.scheduler

import com.orka.core.common.UrgencyCalculator
import com.orka.core.model.AlarmRegistrar
import com.orka.core.model.BehaviorProfile
import com.orka.core.model.InteractionEvent
import com.orka.core.model.PreEventProfile
import com.orka.core.model.PrimitiveType
import com.orka.core.model.ReminderEvent
import com.orka.core.model.ReminderStatus
import com.orka.core.model.RlTrainer
import com.orka.core.model.SchedulerMode
import com.orka.core.model.SchedulerPolicy
import com.orka.core.model.SchedulingContext
import com.orka.core.model.SettingsRepository
import com.orka.core.model.Task
import com.orka.core.model.TaskRepository
import com.orka.core.model.TaskStatus
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

class PreEventSchedulerPolicy @Inject constructor() {
    fun schedule(task: Task, context: SchedulingContext): List<ReminderEvent> {
        val anchor = task.eventStartTime ?: task.deadline
        val profile = task.preEventProfile ?: PreEventProfile.MEETING
        val now = context.now
        val secondsUntilEvent = Duration.between(now, anchor).seconds
        if (secondsUntilEvent <= 0) return emptyList()
        val minutesUntilEvent = Duration.between(now, anchor).toMinutes()

        val rawReminders = if (minutesUntilEvent <= 120) {
            urgentPreEventReminders(task, profile, anchor, now)
        } else {
            profileOffsets(profile)
                .mapNotNull { offsetMinutes ->
                    val scheduled = anchor.minus(Duration.ofMinutes(offsetMinutes))
                    if (scheduled.isAfter(now)) {
                        val adjusted = applyQuietHoursPolicy(scheduled, offsetMinutes, anchor)
                        // Quiet hours may have moved it, so the lead time is measured, not assumed.
                        val minutesBefore = Duration.between(adjusted, anchor).toMinutes()
                        ReminderEvent(
                            taskId = task.id,
                            scheduledTime = adjusted,
                            sequenceNumber = 0,
                            alarmManagerId = 0,
                            primitiveType = PrimitiveType.EVENT,
                            preEventProfile = profile,
                            minutesBeforeAnchor = minutesBefore,
                            reminderLabel = reminderLabel(task.title, profile, adjusted, anchor),
                            schedulerMode = SchedulerMode.RULE_BASED,
                        )
                    } else {
                        null
                    }
                }
        }

        return rawReminders
            .filter { it.scheduledTime.isBefore(anchor) || it.scheduledTime == anchor }
            .sortedBy { it.scheduledTime }
            .apart { it.scheduledTime }
            .mapIndexed { index, reminder ->
                reminder.copy(
                    sequenceNumber = index + 1,
                    alarmManagerId = stableAlarmId(task.id, index),
                )
            }
    }

    private fun urgentPreEventReminders(
        task: Task,
        profile: PreEventProfile,
        anchor: Instant,
        now: Instant,
    ): List<ReminderEvent> {
        val minutesUntilEvent = Duration.between(now, anchor).toMinutes().coerceAtLeast(1)
        val halfway = now.plus(Duration.ofMinutes((minutesUntilEvent / 2).coerceAtLeast(1)))
        val tenBefore = anchor.minus(Duration.ofMinutes(10))

        // Not right away: whoever just typed it hasn't forgotten it yet. Unless there is no later.
        return listOf(halfway, tenBefore)
            .filter { it.isAfter(now.plusSeconds(50)) && it.isBefore(anchor) }
            .ifEmpty { listOf(now.plusSeconds(10)) }
            .map { scheduled ->
                val minutesBefore = Duration.between(scheduled, anchor).toMinutes().coerceAtLeast(0)
                ReminderEvent(
                    taskId = task.id,
                    scheduledTime = scheduled,
                    sequenceNumber = 0,
                    alarmManagerId = 0,
                    primitiveType = PrimitiveType.EVENT,
                    preEventProfile = profile,
                    minutesBeforeAnchor = minutesBefore,
                    reminderLabel = reminderLabel(task.title, profile, scheduled, anchor),
                    schedulerMode = SchedulerMode.RULE_BASED,
                )
            }
    }

    private fun profileOffsets(profile: PreEventProfile): List<Long> = when (profile) {
        PreEventProfile.MEETING -> listOf(24 * 60L, 2 * 60L, 30L, 5L)
        PreEventProfile.EXAM -> listOf(2 * 24 * 60L, 24 * 60L, 3 * 60L, 60L, 15L)
        PreEventProfile.APPOINTMENT -> listOf(24 * 60L, 2 * 60L, 30L)
        PreEventProfile.TRAVEL -> listOf(24 * 60L, 3 * 60L, 90L, 30L)
        PreEventProfile.CALL -> listOf(60L, 10L, 2L)
        PreEventProfile.DEADLINE_EVENT -> listOf(3 * 24 * 60L, 24 * 60L, 3 * 60L, 30L)
    }

    private fun applyQuietHoursPolicy(scheduled: Instant, minutesBefore: Long, anchor: Instant): Instant {
        // The last half hour before an event matters more than sleep.
        if (minutesBefore <= 30L || !scheduled.isInQuietHours()) return scheduled
        val morning = scheduled.nextMorningSlot()
        return if (morning.isBefore(anchor)) morning else scheduled
    }

    /** Built from the real gap between the reminder and the event, so it can never misstate it. */
    private fun reminderLabel(title: String, profile: PreEventProfile, scheduled: Instant, anchor: Instant): String {
        val minutes = Duration.between(scheduled, anchor).toMinutes().coerceAtLeast(0)
        val time = TIME_FORMATTER.format(anchor.atZone(IST_ZONE_ID))
        val lead = leadPhrase(scheduled, anchor, minutes, time)
        val subject = if (profile == PreEventProfile.CALL && !title.trim().startsWith("call", ignoreCase = true)) {
            "Call $title"
        } else {
            title
        }
        val hint = when (profile) {
            PreEventProfile.EXAM -> when {
                minutes > 36 * 60 -> "Start review now."
                minutes > 12 * 60 -> "Final review."
                minutes in 31..90 -> "Leave now if needed."
                else -> null
            }
            PreEventProfile.APPOINTMENT -> when {
                minutes in 91..240 -> "Confirm if needed."
                minutes in 16..90 -> "Leave time to travel."
                else -> null
            }
            PreEventProfile.TRAVEL -> when {
                minutes > 12 * 60 -> "Check documents."
                minutes in 121..12 * 60 -> "Finish packing."
                minutes in 31..120 -> "Start heading out."
                else -> null
            }
            PreEventProfile.DEADLINE_EVENT -> when {
                minutes > 36 * 60 -> "Begin now."
                minutes in 31..240 -> "Final window."
                else -> null
            }
            PreEventProfile.MEETING, PreEventProfile.CALL -> null
        }
        val verb = if (profile == PreEventProfile.DEADLINE_EVENT) " closes" else ""
        return listOfNotNull("$subject$verb $lead", hint).joinToString(separator = ". ")
    }

    private fun leadPhrase(scheduled: Instant, anchor: Instant, minutes: Long, time: String): String {
        val days = ChronoUnit.DAYS.between(
            scheduled.atZone(IST_ZONE_ID).toLocalDate(),
            anchor.atZone(IST_ZONE_ID).toLocalDate(),
        )
        return when {
            minutes < 2 -> "now"
            minutes < 60 -> "in $minutes minutes"
            days >= 2 -> "in $days days, at $time"
            days == 1L && minutes >= 6 * 60 -> "tomorrow at $time"
            minutes % 60 == 0L -> "in ${minutes / 60} ${if (minutes == 60L) "hour" else "hours"}, at $time"
            else -> "in ${minutes / 60}h ${minutes % 60}m, at $time"
        }
    }
}

/**
 * Deterministic ladder of reminders counted back from the deadline. The rungs depend on how far off
 * the deadline is; every ladder ends with the last moment the work can sensibly begin (from the
 * effort estimate) and a final hour. Rungs that have already gone by are dropped, never fired late.
 */
class RuleBasedSchedulerPolicy @Inject constructor() : SchedulerPolicy {
    override val mode: SchedulerMode = SchedulerMode.RULE_BASED

    override suspend fun schedule(task: Task, context: SchedulingContext): List<ReminderEvent> {
        val now = context.now
        val remaining = Duration.between(now, task.deadline)
        if (remaining.isZero || remaining.isNegative) return emptyList()

        val hoursRemaining = remaining.toHours()
        val ladder = when {
            hoursRemaining <= 24 -> listOf(12, 8, 4)
            hoursRemaining <= 72 -> listOf(36, 18, 6)
            hoursRemaining <= 24 * 5 -> listOf(96, 48, 12)
            else -> listOf(144, 72, 24)
        }.map { Duration.ofHours(it.toLong()) }

        val times = (ladder + latestSensibleStart(task.estimatedEffortMinutes) + Duration.ofHours(1))
            .sortedDescending()
            .spacedBy(MIN_SPACING)
            .map { task.deadline.minus(it) }
            .filter { it.isAfter(now.plus(MIN_LEAD)) }
            .map { avoidQuietHours(it, task.deadline, now) }
            .ifEmpty { imminentTimes(task.deadline, now, remaining) }
            .sorted()
            .apart { it }

        return times.mapIndexed { index, time ->
            ReminderEvent(
                taskId = task.id,
                scheduledTime = time,
                sequenceNumber = index + 1,
                alarmManagerId = stableAlarmId(task.id, index),
                primitiveType = PrimitiveType.TASK,
                preEventProfile = null,
                minutesBeforeAnchor = Duration.between(time, task.deadline).toMinutes(),
                schedulerMode = mode,
            )
        }
    }

    /** Due within the hour or so: once halfway, once shortly before. */
    private fun imminentTimes(deadline: Instant, now: Instant, remaining: Duration): List<Instant> {
        val halfway = now.plus(remaining.dividedBy(2))
        val shortlyBefore = deadline.minus(Duration.ofMinutes(10))
        return listOf(halfway, shortlyBefore).filter { it.isAfter(now.plusSeconds(60)) }.ifEmpty { listOf(halfway) }
    }

    private fun List<Duration>.spacedBy(minimum: Duration): List<Duration> =
        fold(emptyList()) { kept, next ->
            if (kept.isEmpty() || kept.last().minus(next) >= minimum) kept + next else kept
        }

    private companion object {
        val MIN_LEAD: Duration = Duration.ofMinutes(5)
        val MIN_SPACING: Duration = Duration.ofMinutes(30)
    }
}

class AdaptiveSchedulerPolicy @Inject constructor() : SchedulerPolicy {
    override val mode: SchedulerMode = SchedulerMode.ADAPTIVE

    override suspend fun schedule(task: Task, context: SchedulingContext): List<ReminderEvent> {
        val ruleBased = RuleBasedSchedulerPolicy().schedule(task, context)
        if (ruleBased.isEmpty()) return emptyList()

        val snoozeRate = context.profile.categorySnoozeRates[task.category] ?: context.profile.snoozeRate
        // Someone who tends to snooze this category gets nudged earlier; someone who doesn't, later.
        val shift = Duration.ofHours(if (snoozeRate > 0.5f) -1 else 1)
        val earliest = context.now.plusSeconds(30)
        val latest = task.deadline.minus(Duration.ofMinutes(15)).takeIf { it.isAfter(earliest) }

        val adapted = if (latest == null) {
            emptyList()
        } else {
            ruleBased
                .map { minOf(it.scheduledTime.plus(shift), latest) }
                .map { alignToProductiveWindow(it, context.profile, earliest, latest) }
                .filter { it.isAfter(earliest) }
        }

        // Shifting can move every rung into the past when the deadline is close; the unshifted
        // schedule is then the better answer than none.
        return adapted.ifEmpty { ruleBased.map { it.scheduledTime } }
            .sorted()
            .apart { it }
            .mapIndexed { index, time ->
                ReminderEvent(
                    taskId = task.id,
                    scheduledTime = time,
                    sequenceNumber = index + 1,
                    alarmManagerId = stableAlarmId(task.id, index),
                    primitiveType = PrimitiveType.TASK,
                    minutesBeforeAnchor = Duration.between(time, task.deadline).toMinutes(),
                    schedulerMode = mode,
                )
            }
    }

    /** Moves [time] to the nearest edge of the productive window that lies in [earliest]..[latest]. */
    private fun alignToProductiveWindow(
        time: Instant,
        profile: BehaviorProfile,
        earliest: Instant,
        latest: Instant,
    ): Instant {
        val zoned = time.atZone(IST_ZONE_ID)
        val start = profile.productiveStartHour
        val end = profile.productiveEndHour
        val inWindow = if (start <= end) zoned.hour in start..end else zoned.hour >= start || zoned.hour <= end
        if (inWindow) return time

        val nextStart = zoned.truncatedTo(ChronoUnit.HOURS).withHour(start)
            .let { if (it.toInstant().isBefore(time)) it.plusDays(1) else it }.toInstant()
        val previousEnd = zoned.truncatedTo(ChronoUnit.HOURS).withHour(end)
            .let { if (it.toInstant().isAfter(time)) it.minusDays(1) else it }.toInstant()

        return listOf(nextStart, previousEnd)
            .filter { it.isAfter(earliest) && !it.isAfter(latest) }
            .minByOrNull { Duration.between(time, it).abs() }
            ?: time
    }
}

@Singleton
class SchedulerOrchestrator @Inject constructor(
    private val ruleBased: RuleBasedSchedulerPolicy,
    private val adaptive: AdaptiveSchedulerPolicy,
    private val preEvent: PreEventSchedulerPolicy,
    private val alarmRegistrar: AlarmRegistrar,
    private val taskRepository: TaskRepository,
    private val settingsRepository: SettingsRepository,
    private val rlTrainer: RlTrainer,
) {
    suspend fun schedule(task: Task, context: SchedulingContext): Pair<SchedulerMode, List<ReminderEvent>> {
        if (task.primitiveType == PrimitiveType.EVENT) {
            return SchedulerMode.RULE_BASED to preEvent.schedule(task, context)
        }

        if (task.primitiveType == PrimitiveType.DERIVED_TASK_EVENT) {
            val eventTask = task.copy(
                primitiveType = PrimitiveType.EVENT,
                deadline = task.eventStartTime ?: task.deadline,
            )
            val eventReminders = preEvent.schedule(eventTask, context)
            val (_, taskReminders) = scheduleAdaptiveOrRule(
                task.copy(
                    primitiveType = PrimitiveType.TASK,
                    preEventProfile = null,
                    eventStartTime = null,
                ),
                context,
                settingsRepository.current().adaptiveSchedulingEnabled,
            )

            // Where both ring at about the same moment, the event's says more: it names the start.
            val merged = (eventReminders + taskReminders.filter { task -> eventReminders.none { it.scheduledTime.isCloseTo(task.scheduledTime) } })
                .sortedBy { it.scheduledTime }
                .mapIndexed { index, reminder ->
                    reminder.copy(
                        sequenceNumber = index + 1,
                        alarmManagerId = stableAlarmId(task.id, index),
                    )
                }
            return SchedulerMode.RULE_BASED to merged
        }

        val settings = settingsRepository.current()
        return when {
            settings.rlSchedulingEnabled -> {
                val recommendation = rlTrainer.recommend(task, context)
                if (recommendation != null) {
                    val finalTimes = rlTimes(task, context, recommendation.nextReminderDelayHours)
                    val reminders = finalTimes.mapIndexed { index, time ->
                        ReminderEvent(
                            taskId = task.id,
                            scheduledTime = time,
                            sequenceNumber = index + 1,
                            alarmManagerId = stableAlarmId(task.id, index),
                            primitiveType = PrimitiveType.TASK,
                            preEventProfile = null,
                            minutesBeforeAnchor = Duration.between(time, task.deadline).toMinutes(),
                            schedulerMode = SchedulerMode.RL,
                        )
                    }

                    SchedulerMode.RL to reminders
                } else {
                    scheduleAdaptiveOrRule(task, context, settings.adaptiveSchedulingEnabled)
                }
            }

            else -> scheduleAdaptiveOrRule(task, context, settings.adaptiveSchedulingEnabled)
        }
    }

    /**
     * The policy only learns when to nudge *next*, so its pick leads and a fixed safety ladder
     * follows: the last sensible start for this much work, then 15 and 5 minutes before. If that
     * leaves more than three silent days in between, the rule-based rungs fill the gap.
     */
    private suspend fun rlTimes(task: Task, context: SchedulingContext, delayHours: Int): List<Instant> {
        val minValidTime = context.now.plusSeconds(30)
        val primary = avoidQuietHours(
            context.now.plus(Duration.ofHours(delayHours.toLong())),
            task.deadline,
            context.now,
        )
        val lastStart = avoidQuietHours(
            task.deadline.minus(latestSensibleStart(task.estimatedEffortMinutes)),
            task.deadline,
            context.now,
        )
        val fill = if (Duration.between(primary, lastStart) > Duration.ofHours(72)) {
            ruleBased.schedule(task, context).map { it.scheduledTime }.filter { it.isAfter(primary) && it.isBefore(lastStart) }
        } else {
            emptyList()
        }
        val candidates = listOf(primary, lastStart) + fill +
            task.deadline.minus(Duration.ofMinutes(15)) +
            task.deadline.minus(Duration.ofMinutes(5))

        return candidates
            .filter { it.isAfter(minValidTime) && it.isBefore(task.deadline) }
            .sorted()
            .apart { it }
            .ifEmpty { ruleBased.schedule(task, context).map { it.scheduledTime } }
    }

    private suspend fun scheduleAdaptiveOrRule(
        task: Task,
        context: SchedulingContext,
        adaptiveEnabled: Boolean,
    ): Pair<SchedulerMode, List<ReminderEvent>> {
        return if (adaptiveEnabled && context.profile.totalInteractions >= ADAPTIVE_MIN_INTERACTIONS) {
            SchedulerMode.ADAPTIVE to adaptive.schedule(task, context)
        } else {
            SchedulerMode.RULE_BASED to ruleBased.schedule(task, context)
        }
    }

    suspend fun persistSchedule(taskId: String, reminders: List<ReminderEvent>) {
        alarmRegistrar.cancelForTask(taskId)
        taskRepository.replaceReminders(taskId, reminders)
        if (reminders.isNotEmpty()) {
            alarmRegistrar.register(reminders)
        }
    }

    /** Adds a reminder at [until] while keeping every reminder already planned after it. */
    suspend fun snooze(task: Task, until: Instant) {
        val stillAhead = taskRepository.observeReminders(task.id).first()
            .filter { it.status == ReminderStatus.SCHEDULED && it.scheduledTime.isAfter(until) && !it.scheduledTime.isCloseTo(until) }
        persistRenumbered(task, listOf(followUp(task, until)) + stillAhead)
    }

    /**
     * Acknowledging the last planned reminder would otherwise end the conversation about an open
     * task. Does nothing if another reminder is already on its way.
     */
    suspend fun ensureFollowUp(task: Task, delay: Duration, now: Instant = Instant.now()) {
        val hasNext = taskRepository.observeReminders(task.id).first()
            .any { it.status == ReminderStatus.SCHEDULED && it.scheduledTime.isAfter(now) }
        if (hasNext) return
        persistRenumbered(task, listOf(followUp(task, clampSnooze(task, now, delay))))
    }

    /** Moves the task (and its event start, by the same amount) and rebuilds its reminders. */
    suspend fun reschedule(
        task: Task,
        newDeadline: Instant,
        profile: BehaviorProfile,
        history: List<InteractionEvent>,
        now: Instant = Instant.now(),
    ): Task {
        val delta = Duration.between(task.deadline, newDeadline)
        val updated = task.copy(
            deadline = newDeadline,
            eventStartTime = task.eventStartTime?.plus(delta),
            updatedAt = now,
            status = TaskStatus.PENDING,
            urgencyScore = UrgencyCalculator.urgencyScore(newDeadline, now, task.estimatedEffortMinutes),
        )
        taskRepository.upsertTask(updated)
        val (_, reminders) = schedule(updated, SchedulingContext(profile, history, now))
        persistSchedule(updated.id, reminders)
        return updated
    }

    private fun followUp(task: Task, at: Instant) = ReminderEvent(
        taskId = task.id,
        scheduledTime = at,
        sequenceNumber = 0,
        alarmManagerId = 0,
        primitiveType = task.primitiveType,
        preEventProfile = task.preEventProfile,
        minutesBeforeAnchor = Duration.between(at, task.eventStartTime ?: task.deadline).toMinutes().takeIf { it >= 0 },
    )

    private suspend fun persistRenumbered(task: Task, reminders: List<ReminderEvent>) = persistSchedule(
        task.id,
        reminders.sortedBy { it.scheduledTime }.mapIndexed { index, reminder ->
            reminder.copy(sequenceNumber = index + 1, alarmManagerId = stableAlarmId(task.id, index))
        },
    )
}

/** Below this many recorded interactions the behavior profile is noise, not signal. */
const val ADAPTIVE_MIN_INTERACTIONS = 12

/** Same time of day as before, on the first later day that is still at least an hour away. */
fun defaultRescheduleDeadline(task: Task, now: Instant): Instant {
    val earliest = now.plus(Duration.ofHours(1))
    val daysBehind = Duration.between(task.deadline, earliest).toDays().coerceAtLeast(0)
    val candidate = task.deadline.plus(Duration.ofDays(daysBehind + 1))
    return if (candidate.isAfter(earliest)) candidate else candidate.plus(Duration.ofDays(1))
}

/** Snoozing past the deadline would defeat the reminder, so it stops five minutes short of it. */
fun clampSnooze(task: Task, now: Instant, wanted: Duration): Instant {
    val anchor = task.eventStartTime ?: task.deadline
    val lastUseful = anchor.minus(Duration.ofMinutes(5))
    val target = now.plus(wanted)
    return if (target.isAfter(lastUseful) && lastUseful.isAfter(now.plusSeconds(60))) lastUseful else target
}

internal fun stableAlarmId(taskId: String, index: Int): Int = (taskId.hashCode() * 31) + index
