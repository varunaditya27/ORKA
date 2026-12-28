package com.orka.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.shadows.ShadowLooper

/** Runs the real activities against the real Hilt graph and Room database on the JVM. */
abstract class AppHarness {
    @get:Rule
    val compose = createEmptyComposeRule()

    protected val context = ApplicationProvider.getApplicationContext<Context>()
    protected val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)
    protected val notifications = context.getSystemService(NotificationManager::class.java)
    protected var scenario: ActivityScenario<*>? = null

    @Before
    fun setUp() = runBlocking { graph.settings().update { it.copy(onboardingCompleted = true) } }

    @After
    fun tearDown() {
        scenario?.close()
    }

    protected fun exists(text: String, substring: Boolean = false) =
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()

    protected fun waitFor(text: String, substring: Boolean = false) = waitUntil("'$text' on screen") { exists(text, substring) }

    /** Work hops between Room's threads and the main looper, which Robolectric only runs on request. */
    protected fun waitUntil(what: String, timeoutMillis: Long = 15_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMillis
        while (!condition()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting for $what")
            ShadowLooper.idleMainLooper()
            compose.waitForIdle()
            Thread.sleep(20)
        }
    }

    protected fun openMain(reminderId: String? = null) {
        scenario = ActivityScenario.launch<MainActivity>(
            Intent(context, MainActivity::class.java).putExtra("reminder_id", reminderId),
        )
    }

    protected fun openAlarm(reminderId: String) {
        scenario = ActivityScenario.launch<AlarmActivity>(
            Intent(context, AlarmActivity::class.java).putExtra("reminder_id", reminderId),
        )
    }

    protected fun seedTask(title: String, dueIn: Duration = Duration.ofHours(10)): Task = runBlocking {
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

    protected fun seedReminder(task: Task, at: Instant, status: ReminderStatus = ReminderStatus.SCHEDULED): ReminderEvent {
        val reminder = ReminderEvent(taskId = task.id, scheduledTime = at, sequenceNumber = 1, alarmManagerId = at.hashCode(), status = status)
        runBlocking {
            val existing = graph.tasks().getAllScheduledReminders().filter { it.taskId == task.id }
            graph.tasks().replaceReminders(task.id, existing + reminder)
        }
        return reminder
    }

    protected fun fire(reminderId: String) {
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

    protected fun openCapture() {
        waitUntil("the New task button") { compose.onAllNodesWithContentDescription("New task").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("New task").performClick()
        waitFor("Next")
    }

    protected fun captureTask(text: String) {
        openCapture()
        compose.onNode(hasSetTextAction()).performTextInput(text)
        compose.onNodeWithText("Next").performClick()
        waitFor("Save task")
        compose.onNodeWithText("Save task").performClick()
        waitFor("Suggest a time")
    }

    protected fun click(text: String) = compose.onNodeWithText(text).performScrollToIfNeeded().performClick()

    private fun SemanticsNodeInteraction.performScrollToIfNeeded() = apply { runCatching { performScrollTo() } }

    protected fun back() = scenario!!.onActivity { (it as ComponentActivity).onBackPressedDispatcher.onBackPressed() }
}
