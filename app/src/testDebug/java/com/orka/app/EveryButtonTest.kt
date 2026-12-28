package com.orka.app

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.google.common.truth.Truth.assertThat
import com.orka.core.model.Task
import com.orka.core.model.TaskStatus
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Each button, and what the user gets for pressing it. Those with stories of their own are in the other two. */
@RunWith(RobolectricTestRunner::class)
class EveryButtonTest : AppHarness() {
    private fun saved(task: Task) = runBlocking { graph.tasks().getTask(task.id) }!!
    private fun upcoming(task: Task) = runBlocking { graph.tasks().getAllScheduledReminders() }.filter { it.taskId == task.id && it.scheduledTime.isAfter(Instant.now()) }

    private fun answerAlarm(button: String, dueIn: Duration = Duration.ofHours(10)): Task {
        val task = seedTask("Pay fees", dueIn)
        openAlarm(seedReminder(task, Instant.now().minusSeconds(1)).id)
        waitFor(button)
        click(button)
        waitUntil("the alarm to close") {
            var closing = false
            scenario!!.onActivity { closing = it.isFinishing }
            closing
        }
        return task
    }

    @Test
    fun start() = assertThat(saved(answerAlarm("Start")).status).isEqualTo(TaskStatus.ACTIVE)

    @Test
    fun done() = assertThat(saved(answerAlarm("Done")).status).isEqualTo(TaskStatus.COMPLETED)

    @Test
    fun cancelTask() = assertThat(saved(answerAlarm("Cancel task")).status).isEqualTo(TaskStatus.DISMISSED)

    @Test
    fun gotItLeavesAnotherReminderAhead() = assertThat(upcoming(answerAlarm("Got it"))).isNotEmpty()

    @Test
    fun snoozeRingsAgainWhenItSaid() {
        val next = upcoming(answerAlarm("Snooze 30m")).minOf { it.scheduledTime }
        assertThat(Duration.between(Instant.now(), next).toMinutes()).isIn(28L..30L)
    }

    @Test
    fun longSnooze() {
        val next = upcoming(answerAlarm("Snooze 3h", Duration.ofDays(4))).minOf { it.scheduledTime }
        assertThat(Duration.between(Instant.now(), next).toMinutes()).isIn(178L..180L)
    }

    @Test
    fun removedRemindersStayRemovedAndRestoredOnesReturn() {
        openMain()
        openCapture()
        compose.onNode(hasSetTextAction()).performTextInput("Submit form in 6 days")
        compose.onNodeWithText("Next").performClick()
        waitFor("Save task")
        val remove = { compose.onAllNodesWithContentDescription("Remove reminder") }
        val planned = remove().fetchSemanticsNodes().size
        remove().onFirst().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Restore reminder").performClick()
        compose.waitForIdle()
        assertThat(remove().fetchSemanticsNodes()).hasSize(planned)
        remove().onLast().performClick()
        click("Save task")
        waitFor("Suggest a time")
        val task = runBlocking { graph.tasks().observeActiveTasks().first() }.single()
        waitUntil("the reminders") { upcoming(task).size == planned - 1 }
    }

    @Test
    fun theTwoHalvesOfAPreparationCanBothBeSeen() {
        openMain()
        openCapture()
        compose.onNode(hasSetTextAction()).performTextInput("Study for the OS exam in 6 days at 10am")
        compose.onNodeWithText("Next").performClick()
        waitFor("due at 10:00 AM")
        click("Event")
        waitFor("starts at 10:00 AM")
        click("Edit")
        waitFor("Study for the OS exam in 6 days at 10am")
    }

    @Test
    fun anExampleCanBeUsedAsIs() {
        openMain()
        openCapture()
        click("Call the bank tomorrow morning")
        click("Next")
        waitFor("Save task")
        compose.onAllNodesWithText("Edit").onFirst().performClick()
        waitFor("Next")
        compose.onNodeWithContentDescription("Close").performClick()
        waitFor("All\nclear")
    }

    @Test
    fun cancellingFromTheTaskPageCanBeUndoneFromTheArchive() {
        val task = seedTask("Pay fees")
        openMain()
        waitFor("Pay fees")
        click("Pay fees")
        waitFor("Cancel task")
        click("Cancel task")
        waitFor("Reopen")
        click("Archive")
        waitFor("Pay fees")
        click("Pay fees")
        waitFor("Reopen")
        click("Reopen")
        waitUntil("it to be open again") { saved(task).status == TaskStatus.PENDING }
        waitFor("Mark done")
    }

    @Test
    fun aTimePickedByHandMovesTheTask() {
        val task = seedTask("Pay fees", Duration.ofDays(3))
        openMain()
        waitFor("Pay fees")
        click("Pay fees")
        waitFor("Pick a time")
        click("Pick a time")
        // The task's own day and time are filled in; choosing the 28th of a later month needs no typing.
        compose.onNodeWithContentDescription("Change to next month").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(" 28, ", substring = true).onLast().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Next").onFirst().performClick()
        waitFor("Set time")
        click("Set time")
        waitUntil("the move") { saved(task).deadline.isAfter(task.deadline.plus(Duration.ofDays(5))) }
        waitUntil("reminders for the new time") { upcoming(task).isNotEmpty() }
    }

    @Test
    fun smartTimingIsRemembered() {
        openMain()
        waitFor("Settings")
        click("Settings")
        waitFor("Smart timing")
        val isOn = { runBlocking { graph.settings().current() }.let { it.adaptiveSchedulingEnabled || it.rlSchedulingEnabled } }
        val before = isOn()
        click("Smart timing")
        waitUntil("the switch") { isOn() != before }
        click("Smart timing")
        waitUntil("the switch back") { isOn() == before }
    }

    @Test
    fun fixLeadsToSetupAndSkippingItReturnsToTheApp() {
        openMain()
        waitFor("Settings")
        click("Settings")
        waitFor("Alarm check")
        click("Alarm check")
        waitFor("Fix")
        click("Fix")
        waitFor("Skip for now")
        click("Skip for now")
        waitFor("All\nclear")
    }

    @Test
    fun turningThePhoneLosesNothing() {
        val task = seedTask("Pay fees")
        openMain()
        openCapture()
        compose.onNode(hasSetTextAction()).performTextInput("Submit form by tomorrow 5pm")
        scenario!!.recreate()
        waitFor("Submit form by tomorrow 5pm")
        compose.onNodeWithText("Next").performClick()
        waitFor("Save task")
        scenario!!.recreate()
        waitFor("Save task")
        back()
        waitFor("Next")
        compose.onNodeWithContentDescription("Close").performClick()
        waitFor("Pay fees")
        click("Pay fees")
        waitFor("Suggest a time")
        click("Suggest a time")
        waitFor("Move to", substring = true)
        scenario!!.recreate()
        waitFor("Move to", substring = true)
        assertThat(saved(task).deadline).isEqualTo(task.deadline)
    }
}
