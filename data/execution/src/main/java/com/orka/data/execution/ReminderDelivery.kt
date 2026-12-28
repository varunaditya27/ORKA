package com.orka.data.execution

import com.orka.core.model.BehaviorProfileRepository
import com.orka.core.model.InteractionEvent
import com.orka.core.model.InteractionType
import com.orka.core.model.ReminderEvent
import com.orka.core.model.ReminderStatus
import com.orka.core.model.Task
import com.orka.core.model.TaskRepository
import com.orka.core.model.TaskStatus
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

internal val Task.isOpen: Boolean
    get() = status != TaskStatus.COMPLETED && status != TaskStatus.DISMISSED

/** Decides what a firing alarm means, kept apart from the BroadcastReceiver so it can be tested. */
@Singleton
class ReminderDelivery @Inject constructor(
    private val taskRepository: TaskRepository,
    private val behaviorProfileRepository: BehaviorProfileRepository,
) {
    /**
     * Records the delivery and returns the text to show, or null when nothing should be shown: the
     * reminder was replaced or already handled, or its task is finished. An alarm can outlive its
     * row (the process may die between the database write and AlarmManager), and showing one then
     * would raise an undismissable notification that leads to an empty alarm screen.
     */
    suspend fun deliver(reminderId: String, now: Instant = Instant.now()): String? {
        val reminder = taskRepository.getReminder(reminderId) ?: return null
        if (reminder.status != ReminderStatus.SCHEDULED) return null
        val task = taskRepository.getTask(reminder.taskId)
        if (task == null || !task.isOpen) {
            taskRepository.updateReminders(listOf(reminder.copy(status = ReminderStatus.CANCELLED)))
            return null
        }

        recordIgnoredPredecessor(task, now)
        taskRepository.markReminderDelivered(reminderId, now)
        return reminder.reminderLabel ?: task.title
    }

    /**
     * An alarm nobody reacted to leaves no trace by itself. Once the next one fires, the silence is
     * an answer: record it, so the behavior profile and the RL trainer learn from ignored reminders
     * and not only from the ones that got a tap.
     */
    private suspend fun recordIgnoredPredecessor(task: Task, now: Instant) {
        val previous = taskRepository.observeReminders(task.id).first()
            .filter { it.status == ReminderStatus.FIRED }
            .maxByOrNull { it.actualFireTime ?: it.scheduledTime } ?: return
        val firedAt = previous.actualFireTime ?: previous.scheduledTime
        val answered = taskRepository.observeInteractions(task.id).first()
            .any { it.reminderId == previous.id || !it.timestamp.isBefore(firedAt) }
        if (answered) return

        val event = InteractionEvent(
            taskId = task.id,
            reminderId = previous.id,
            type = InteractionType.IGNORE,
            timestamp = now,
        )
        taskRepository.recordInteraction(event)
        behaviorProfileRepository.updateFromInteraction(task, event)
    }
}

internal data class MissedReminderPlan(
    val catchUp: List<ReminderEvent>,
    val missed: List<ReminderEvent>,
)

/**
 * What to do about reminders whose time went by while the phone was off or the app was killed. An
 * open task whose deadline is still ahead gets its most recent one delivered now; the rest are
 * recorded as missed instead of lingering as "next reminder" forever.
 */
internal fun planMissedReminders(
    overdue: List<ReminderEvent>,
    tasks: Map<String, Task>,
    now: Instant,
): MissedReminderPlan {
    // One that is due this very moment is probably being delivered right now.
    val settled = overdue.filter { it.scheduledTime.isBefore(now.minus(DELIVERY_GRACE)) }
    val catchUp = settled.groupBy { it.taskId }.mapNotNull { (taskId, reminders) ->
        val task = tasks[taskId] ?: return@mapNotNull null
        val anchor = task.eventStartTime ?: task.deadline
        if (!task.isOpen || !anchor.isAfter(now.plus(CATCH_UP_DELAY))) return@mapNotNull null
        val at = now.plus(CATCH_UP_DELAY)
        reminders.maxBy { it.scheduledTime }.copy(
            scheduledTime = at,
            minutesBeforeAnchor = Duration.between(at, anchor).toMinutes(),
            // "in 2 hours" was written for the original time.
            reminderLabel = null,
        )
    }
    val rearmed = catchUp.map { it.id }.toSet()
    return MissedReminderPlan(
        catchUp = catchUp,
        missed = settled.filter { it.id !in rearmed }.map { it.copy(status = ReminderStatus.MISSED) },
    )
}

private val DELIVERY_GRACE: Duration = Duration.ofMinutes(2)
private val CATCH_UP_DELAY: Duration = Duration.ofSeconds(30)
