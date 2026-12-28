package com.orka.app

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.PowerManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.orka.core.model.ReminderEvent
import com.orka.core.model.ReminderStatus
import com.orka.core.model.Task
import com.orka.core.model.TaskCategory
import com.orka.data.execution.OrkaAlarmReceiver
import dagger.hilt.android.EntryPointAccessors
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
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
class AppFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var scenario: ActivityScenario<*>? = null

    @Before
    fun setUp() = runBlocking { graph.settings().update { it.copy(onboardingCompleted = true) } }

    @After
    fun tearDown() {
        scenario?.close()
    }

    private fun exists(text: String, substring: Boolean = false) =
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(text: String, substring: Boolean = false) = waitUntil("'$text' on screen") { exists(text, substring) }

    /** Work hops between Room's threads and the main looper, which Robolectric only runs on request. */
    private fun waitUntil(what: String, timeoutMillis: Long = 15_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMillis
        while (!condition()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting for $what")
            ShadowLooper.idleMainLooper()
            compose.waitForIdle()
            Thread.sleep(20)
        }
    }

    private fun openMain(reminderId: String? = null) {
        scenario = ActivityScenario.launch<MainActivity>(
            Intent(context, MainActivity::class.java).putExtra("reminder_id", reminderId),
        )
    }

    private fun openAlarm(reminderId: String) {
        scenario = ActivityScenario.launch<AlarmActivity>(
            Intent(context, AlarmActivity::class.java).putExtra("reminder_id", reminderId),
        )
    }

    private fun seedTask(title: String, dueIn: Duration = Duration.ofHours(10)): Task = runBlocking {
        graph.tasks().upsertTask(
            Task(
                rawInput = title,
                title = title,
                deadline = Instant.now().plus(dueIn).truncatedTo(ChronoUnit.MILLIS),
                deadlineConfidence = 1f,
                category = TaskCategory.ACADEMIC,
                estimatedEffortMinutes = 30,
                urgencyScore = 4f,
            ),
        )
    }

    private fun seedReminder(task: Task, at: Instant, status: ReminderStatus = ReminderStatus.SCHEDULED): ReminderEvent {
        val reminder = ReminderEvent(taskId = task.id, scheduledTime = at, sequenceNumber = 1, alarmManagerId = at.hashCode(), status = status)
        runBlocking {
            val existing = graph.tasks().getAllScheduledReminders().filter { it.taskId == task.id }
            graph.tasks().replaceReminders(task.id, existing + reminder)
        }
        return reminder
    }

    private fun fire(reminderId: String) {
        val before = System.currentTimeMillis()
        OrkaAlarmReceiver().onReceive(
            context,
            Intent(context, OrkaAlarmReceiver::class.java)
                .setAction("com.orka.app.ALARM_TRIGGERED").putExtra("reminder_id", reminderId),
        )
        while (System.currentTimeMillis() - before < 1_500) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(25)
        }
    }

    private fun openCapture() {
        waitUntil("the New task button") { compose.onAllNodesWithContentDescription("New task").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("New task").performClick()
        waitFor("Next")
    }

    private fun captureTask(text: String) {
        openCapture()
        compose.onNode(hasSetTextAction()).performTextInput(text)
        compose.onNodeWithText("Next").performClick()
        waitFor("Save task")
        compose.onNodeWithText("Save task").performClick()
        waitFor("Suggest a time")
    }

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
}
