package com.orka.app

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.AudioAttributes
import android.os.PowerManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import com.google.common.truth.Truth.assertThat
import com.orka.core.model.PrimitiveType
import com.orka.core.model.TaskStatus
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

/**
 * Drives the real activities against the real Hilt graph and Room database on the JVM, so the
 * capture -> alarm -> act loop is checked by `./gradlew test` without a connected device.
 */
@RunWith(RobolectricTestRunner::class)
class AppFlowTest : AppHarness() {
    @Test
    fun backFromTheNewTaskShowsItInTheList() {
        openMain()
        captureTask("Submit form by tomorrow 5pm")
        scenario!!.onActivity { (it as MainActivity).onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        waitUntil("the list") { !exists("Suggest a time") && !exists("Next") }
        waitFor("Submit form", substring = true)
    }

    @Test
    fun tappingATabFromATaskOpensThatTab() {
        openMain()
        captureTask("Submit form by tomorrow 5pm")
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
        waitFor("Smart timing")
    }

    @Test
    fun backFromTheSummaryKeepsWhatWasTyped() {
        openMain()
        openCapture()
        compose.onNode(hasSetTextAction()).performTextInput("Submit form by tomorrow 5pm")
        compose.onNodeWithText("Next").performClick()
        waitFor("Save task")
        scenario!!.onActivity { (it as MainActivity).onBackPressedDispatcher.onBackPressed() }
        waitFor("Submit form by tomorrow 5pm")
        waitFor("Next")
    }

    /** A screen can still be tapped while it animates out; the second tap used to empty the app. */
    @Test
    fun tappingBackTwiceQuicklyStopsAtTheList() {
        seedTask("Pay fees")
        openMain()
        waitFor("Pay fees")
        compose.onNodeWithText("Pay fees").performClick()
        waitFor("Mark done")
        val back = compose.onNodeWithContentDescription("Back").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        scenario!!.onActivity {
            back()
            back()
        }
        waitUntil("the list") { !exists("Mark done") && exists("Pay fees") }
    }

    @Test
    fun aTaskFinishedByMistakeCanBeReopened() {
        val task = seedTask("Pay fees")
        openMain()
        waitFor("Pay fees")
        compose.onNodeWithText("Pay fees").performClick()
        waitFor("Mark done")
        compose.onNodeWithText("Mark done").performClick()
        // Dimmed until finishing the task has been saved completely.
        waitUntil("Reopen to be ready") { compose.onAllNodes(hasText("Reopen") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Reopen").performClick()
        waitFor("Mark done")
        waitUntil("new reminders") { runBlocking { graph.tasks().getAllScheduledReminders().any { it.taskId == task.id } } }
        assertThat(runBlocking { graph.tasks().getTask(task.id) }!!.completedAt).isNull()
    }

    @Test
    fun anEmptyListSaysWhatToDo() {
        openMain()
        waitFor("All\nclear")
    }

    @Test
    fun finishingATaskFromItsNotificationClearsTheNotification() {
        val task = seedTask("Pay fees")
        val reminder = seedReminder(task, Instant.now().minusSeconds(1))
        fire(reminder.id)
        assertThat(shadowOf(notifications).size()).isEqualTo(1)

        openMain(reminder.id)
        waitFor("Mark done")
        compose.onNodeWithText("Mark done").performClick()
        waitUntil("completion") { runBlocking { graph.tasks().getTask(task.id)?.completedAt != null } }
        waitUntil("the notification to go", 5_000) { shadowOf(notifications).size() == 0 }
    }

    @Test
    fun anAlarmForADeletedReminderStaysSilent() {
        fire("no-such-reminder")
        assertThat(shadowOf(notifications).size()).isEqualTo(0)
    }

    @Test
    fun firedRemindersAreNotListedAsUpcoming() {
        val task = seedTask("Pay fees")
        val reminder = seedReminder(task, Instant.now().minusSeconds(60))
        runBlocking { graph.tasks().markReminderDelivered(reminder.id, Instant.now()) }
        openMain(reminder.id)
        waitFor("Suggest a time")
        waitFor("None left")
    }

    @Test
    fun alarmTitleIsReadable() {
        val task = seedTask("Pay fees")
        val reminder = seedReminder(task, Instant.now().minusSeconds(1))
        openAlarm(reminder.id)
        waitFor("Pay fees")
        compose.waitForIdle()
        val bounds = compose.onAllNodesWithText("Pay fees").onFirst().fetchSemanticsNode().boundsInWindow
        var brightest = 0f
        var darkest = 1f
        scenario!!.onActivity { activity ->
            val root = (activity as AlarmActivity).window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            for (x in bounds.left.toInt() until bounds.right.toInt()) for (y in bounds.top.toInt() until bounds.bottom.toInt()) {
                val luminance = Color.luminance(bitmap.getPixel(x, y))
                brightest = maxOf(brightest, luminance)
                darkest = minOf(darkest, luminance)
            }
            System.getProperty("orka.shots")?.let { dir ->
                java.io.File(dir, "alarm.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        assertThat((brightest + 0.05f) / (darkest + 0.05f)).isAtLeast(7f)
    }

    @Test
    fun grantingAPermissionShowsUpAfterRefresh() {
        openMain()
        waitFor("Settings")
        compose.onNodeWithText("Settings").performClick()
        waitFor("Alarm check")
        compose.onNodeWithText("Alarm check").performClick()
        waitFor("Run in background")
        // Let the first real snapshot replace the placeholder one.
        repeat(20) { ShadowLooper.idleMainLooper(); compose.waitForIdle(); Thread.sleep(50) }
        val before = compose.onAllNodesWithContentDescription("Off").fetchSemanticsNodes().size
        shadowOf(context.getSystemService(PowerManager::class.java)).setIgnoringBatteryOptimizations(context.packageName, true)
        // Coming back from system settings.
        scenario!!.moveToState(Lifecycle.State.STARTED)
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        waitUntil("the background check to turn on", 5_000) {
            compose.onAllNodesWithContentDescription("Off").fetchSemanticsNodes().size == before - 1
        }
    }

    @Test
    fun anUnclearTaskCanBeResolvedOrAbandoned() {
        openMain()
        openCapture()
        compose.onNode(hasSetTextAction()).performTextInput("pay the hostel bill")
        compose.onNodeWithText("Next").performClick()
        waitFor("By when?", substring = true)
        compose.onNodeWithText("Back").performScrollTo().performClick()
        waitUntil("the sheet to close") { !exists("Back") }

        compose.onNodeWithText("Next").performClick()
        waitFor("Tomorrow at 9:00 AM")
        compose.onNodeWithText("Tomorrow at 9:00 AM").performClick()
        waitFor("Save task")
        compose.onNodeWithText("Save task").performClick()
        waitFor("Suggest a time")
    }

    @Test
    fun changingTheDeadlineFromTheAlarmShowsTheNewTimeFirst() {
        val task = seedTask("Pay fees", dueIn = Duration.ofMinutes(20))
        val reminder = seedReminder(task, Instant.now().minusSeconds(1))
        openAlarm(reminder.id)
        waitFor("Change deadline")
        compose.onNodeWithText("Change deadline").performClick()
        waitFor("Move to", substring = true)
        assertThat(runBlocking { graph.tasks().getTask(task.id) }!!.deadline).isEqualTo(task.deadline)
        compose.onNodeWithText("Move to", substring = true).performClick()
        waitUntil("the task to move") { runBlocking { graph.tasks().getTask(task.id) }!!.deadline.isAfter(task.deadline) }
    }

    @Test
    fun alarmForAMissingReminderClosesItself() {
        openAlarm("gone")
        waitUntil("the alarm screen to finish") {
            var finishing = false
            scenario!!.onActivity { finishing = (it as AlarmActivity).isFinishing }
            finishing
        }
    }

    @Test
    fun remindersMissedWhileTheAppWasDeadAreRecoveredOnLaunch() {
        val task = seedTask("Pay fees")
        val missed = seedReminder(task, Instant.now().minus(Duration.ofMinutes(30)))
        val upcoming = seedReminder(task, Instant.now().plus(Duration.ofHours(3)))
        openMain()
        waitUntil("the missed reminder to be re-armed") {
            runBlocking { graph.tasks().getReminder(missed.id) }!!.scheduledTime.isAfter(Instant.now())
        }
        waitUntil("both alarms to be set") {
            shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.size >= 2
        }
        assertThat(runBlocking { graph.tasks().getReminder(upcoming.id) }!!.scheduledTime.toEpochMilli())
            .isEqualTo(upcoming.scheduledTime.toEpochMilli())
    }

    @Test
    fun aMeetingThatHasBeenHeldIsOverNotLate() {
        val start = Instant.now().minus(Duration.ofHours(3)).truncatedTo(ChronoUnit.MILLIS)
        val meeting = seedTask("Standup", dueIn = Duration.ofHours(-3))
            .copy(primitiveType = PrimitiveType.EVENT, eventStartTime = start, eventDurationMinutes = 30, deadline = start)
        val running = meeting.copy(id = "running", title = "Workshop", eventDurationMinutes = 300)
        val late = seedTask("Pay fees", dueIn = Duration.ofHours(-3))
        runBlocking {
            graph.tasks().upsertTask(meeting)
            graph.tasks().upsertTask(running)
        }
        openMain()
        waitFor("Pay fees")
        waitUntil("the meeting to go") { !exists("Standup") }
        waitFor("Workshop")
        runBlocking {
            assertThat(graph.tasks().getTask(meeting.id)!!.status).isEqualTo(TaskStatus.COMPLETED)
            assertThat(graph.tasks().getTask(late.id)!!.status).isEqualTo(TaskStatus.OVERDUE)
        }
    }

    @Test
    fun theAlarmRingsAndItsNotificationLeadsToEveryAnswer() {
        val reminder = seedReminder(seedTask("Pay fees"), Instant.now().minusSeconds(1))
        fire(reminder.id)
        val notification = shadowOf(notifications).allNotifications.single()
        val channel = notifications.getNotificationChannel(notification.channelId)
        assertThat(channel.importance).isEqualTo(NotificationManager.IMPORTANCE_HIGH)
        assertThat(channel.audioAttributes.usage).isEqualTo(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
        assertThat(channel.vibrationPattern.toList()).hasSize(8)
        assertThat(shadowOf(notification.contentIntent).savedIntent.action).isEqualTo("com.orka.app.action.SHOW_ALARM")
    }

    /** On a task stack of its own, or answering would drop the user in ORKA instead of where they were. */
    @Test
    fun theAlarmScreenDoesNotDragTheAppIntoView() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, AlarmActivity::class.java), 0)
        assertThat(info.taskAffinity.orEmpty()).isNotEqualTo(context.packageName)
    }
}
