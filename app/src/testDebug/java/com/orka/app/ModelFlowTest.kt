package com.orka.app

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.google.common.truth.Truth.assertThat
import com.orka.core.model.ModelEngineStatus
import com.orka.core.model.Task
import com.orka.core.model.TaskStatus
import com.orka.data.parser.LoadedModel
import com.orka.data.parser.ModelLoader
import java.io.File
import java.io.RandomAccessFile
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The whole app with a language model installed: one that is good, slow, confused or broken. */
@RunWith(RobolectricTestRunner::class)
class ModelFlowTest : AppHarness() {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val modelFile = File(context.filesDir, "model/gemma-4-E4B-it.litertlm")
    private val model = ScriptedModel()

    @Before
    fun installModel() {
        modelFile.parentFile!!.mkdirs()
        RandomAccessFile(modelFile, "rw").use { it.setLength(11L * 1024 * 1024) }
        runBlocking { graph.model().unload() }
        graph.model().loader = model
    }

    @After
    fun removeModel() {
        model.release()
        runBlocking { graph.model().unload() }
        modelFile.delete()
    }

    private class ScriptedModel : ModelLoader, LoadedModel {
        @Volatile var answer: (instructions: String, message: String) -> String = { _, _ -> "" }
        @Volatile var loadGate = CountDownLatch(0)
        @Volatile var replyGate = CountDownLatch(0)
        @Volatile var failsToStart = false
        @Volatile private var stopped = false

        fun release() {
            loadGate.countDown()
            replyGate.countDown()
        }

        override fun load(modelPath: String, retry: Boolean): LoadedModel {
            loadGate.await()
            check(!failsToStart || retry) { "no driver" }
            return this
        }

        override fun reply(instructions: String, message: String, isEnough: (String) -> Boolean): String {
            stopped = false
            while (!replyGate.await(5, TimeUnit.MILLISECONDS)) if (stopped) return ""
            return answer(instructions, message)
        }

        override fun stop() {
            stopped = true
        }

        override fun close() = Unit
    }

    private fun inDays(days: Long, hour: Int): ZonedDateTime =
        ZonedDateTime.now(ist).plusDays(days).with(LocalTime.of(hour, 0))

    private fun type(text: String) {
        openMain()
        openCapture()
        compose.onNode(hasSetTextAction()).performTextInput(text)
        compose.onNodeWithText("Next").performClick()
    }

    /** The way out appears after two seconds, by the clock that the test controls. */
    private fun stopWaiting() {
        assertThat(exists("Don\u2019t wait")).isFalse()
        compose.mainClock.advanceTimeBy(3_500)
        waitFor("Don\u2019t wait")
        click("Don\u2019t wait")
    }

    private fun openTasks(): List<Task> = runBlocking { graph.tasks().observeActiveTasks().first() }

    private fun openDetailOf(task: Task) {
        openMain()
        waitFor(task.title)
        click(task.title)
        waitFor("Suggest a time")
    }

    // ------------------------------------------------------------------------------- capture

    @Test
    fun theModelsReadingIsWhatGetsSaved() {
        val at = inDays(5, 16)
        model.answer = { _, _ -> """{"primitive_type":"TASK","title":"Return the library books","deadline_timestamp":"${at.toOffsetDateTime()}","deadline_confidence":0.95,"category":"ACADEMIC","estimated_effort_minutes":25}""" }
        type("books back to the library before the fine kicks in")
        waitFor("Return the library books")
        click("Save task")
        waitFor("Suggest a time")
        val saved = openTasks().single()
        assertThat(saved.deadline).isEqualTo(at.toInstant())
        assertThat(saved.estimatedEffortMinutes).isEqualTo(25)
        waitUntil("reminders") { runBlocking { graph.tasks().getAllScheduledReminders() }.isNotEmpty() }
    }

    @Test
    fun aSlowModelCanBeSkipped() {
        model.replyGate = CountDownLatch(1)
        type("Submit form by tomorrow 5pm")
        waitFor("Reading...")
        stopWaiting()
        waitFor("Save task")
        waitFor("Submit form")
    }

    @Test
    fun aModelStillLoadingCanBeSkippedAndSettingsSaysSo() {
        model.loadGate = CountDownLatch(1)
        type("Submit form by tomorrow 5pm")
        waitFor("Reading...")
        stopWaiting()
        waitFor("Save task")
        click("Save task")
        waitFor("Suggest a time")
        click("Settings")
        waitFor("Getting ready...")
        model.release()
        waitFor("On")
    }

    @Test
    fun backWhileReadingReturnsToTheText() {
        model.replyGate = CountDownLatch(1)
        type("Submit form by tomorrow 5pm")
        waitFor("Reading...")
        back()
        waitFor("Next")
        waitFor("Submit form by tomorrow 5pm")
    }

    @Test
    fun nonsenseFromTheModelFallsBackToThePlainReading() {
        listOf("I'm sorry, I can't help with that.", "{\"title\":", "[]", "{\"title\":42", "").forEach { nonsense ->
            model.answer = { _, _ -> nonsense }
            type("Submit form by tomorrow 5pm")
            waitFor("Save task")
            waitFor("Submit form")
            scenario!!.close()
        }
    }

    @Test
    fun aTimeThatContradictsTheSentenceIsQuestioned() {
        model.answer = { _, _ -> """{"title":"Submit form","deadline_timestamp":"${inDays(3, 17).toOffsetDateTime()}","deadline_confidence":0.99}""" }
        type("Submit form by tomorrow 5pm")
        waitFor("Save task")
        waitFor("Is this time right?")
    }

    @Test
    fun severalTasksInOneSentenceAreAskedAboutAndSavedSeparately() {
        val rent = inDays(2, 10)
        val gym = inDays(1, 18)
        model.answer = { instructions, _ ->
            if ("turn one sentence into JSON" in instructions) {
                """[{"primitive_type":"TASK","title":"Pay the rent","deadline_timestamp":"${rent.toOffsetDateTime()}","deadline_confidence":0.9},
                   {"primitive_type":"TASK","title":"Buy printer ink","clarification_reason":"no_deadline_detected"},
                   {"primitive_type":"EVENT","title":"Gym with Rahul","deadline_timestamp":"${gym.toOffsetDateTime()}","deadline_confidence":0.9}]"""
            } else {
                ""
            }
        }
        type("pay rent day after tomorrow at 10, buy printer ink, gym with Rahul tomorrow at 6pm")
        waitFor("By when?")
        waitFor("Buy printer ink")
        click("Tomorrow at 9:00 AM")
        waitFor("Save all 3")
        click("Save all 3")
        waitUntil("three tasks") { openTasks().size == 3 }
        val saved = openTasks().associateBy { it.title }
        assertThat(saved.getValue("Pay the rent").deadline).isEqualTo(rent.toInstant())
        assertThat(saved.getValue("Buy printer ink").deadline).isEqualTo(inDays(1, 9).toInstant())
        assertThat(saved.getValue("Gym with Rahul").deadline).isEqualTo(gym.toInstant())
        waitUntil("the list") { exists("Pay the rent") && exists("Gym with Rahul") && !exists("Next") }
    }

    @Test
    fun preparationAndItsEventShareOneAnswer() {
        model.answer = { instructions, _ ->
            if ("turn one sentence into JSON" in instructions) {
                """[{"primitive_type":"TASK","title":"Prepare slides","clarification_reason":"no_deadline_detected"},{"primitive_type":"EVENT","title":"Presentation","clarification_reason":"no_deadline_detected"}]"""
            } else {
                """{"deadline":"${inDays(4, 11).toOffsetDateTime()}"}"""
            }
        }
        type("prepare slides for the presentation")
        // Offered by the model, next to the fixed answers.
        waitFor("Suggested")
        click("Suggested")
        waitFor("Save both")
        waitFor("Prep task")
        click("Save both")
        waitUntil("both") { openTasks().size == 2 }
        assertThat(openTasks().map { it.deadline }.toSet()).containsExactly(inDays(4, 11).toInstant())
        assertThat(openTasks().map { it.linkedEntityId }.toSet()).hasSize(1)
    }

    // --------------------------------------------------------------------------- a broken model

    @Test
    fun aModelThatCannotStartIsReportedAndCanBeRetried() {
        model.failsToStart = true
        type("Submit form by tomorrow 5pm")
        waitFor("Save task")
        click("Save task")
        waitFor("Suggest a time")
        click("Settings")
        waitFor("Couldn\u2019t start. Tap to try again.")
        click("Offline AI")
        waitFor("On")
        assertThat(graph.model().status.value).isEqualTo(ModelEngineStatus.READY)
    }

    // ----------------------------------------------------------------------------- the task page

    @Test
    fun aSuggestedTimeIsShownBeforeAnythingMoves() {
        val task = seedTask("Pay fees")
        val better = inDays(2, 11)
        model.answer = { _, _ -> """{"new_deadline":"${better.toOffsetDateTime()}","reason":"A free morning"}""" }
        openDetailOf(task)
        click("Suggest a time")
        waitFor("A free morning")
        assertThat(openTasks().single().deadline).isEqualTo(task.deadline)
        click("Back")
        waitFor("Suggest a time")

        click("Suggest a time")
        waitFor("Move to", substring = true)
        compose.onNodeWithText("Move to", substring = true).performClick()
        waitUntil("the move") { openTasks().single().deadline == better.toInstant() }
        waitFor("Suggest a time")
    }

    @Test
    fun waitingForASuggestionCanBeCutShort() {
        val task = seedTask("Pay fees")
        model.replyGate = CountDownLatch(1)
        openDetailOf(task)
        click("Suggest a time")
        waitFor("Finding a time...")
        waitFor("Pick a time")
        back()
        waitFor("Mark done")
        click("Mark done")
        waitFor("Reopen")
    }

    // --------------------------------------------------------------------------------- the alarm

    private fun ringingAlarm(title: String, dueIn: Duration, effort: Int = 30): Task {
        val task = seedTask(title, dueIn).copy(estimatedEffortMinutes = effort)
        runBlocking { graph.tasks().upsertTask(task) }
        openAlarm(seedReminder(task, Instant.now().minusSeconds(1)).id)
        waitFor(title)
        return task
    }

    @Test
    fun theSnoozeButtonOffersWhatTheModelSuggests() {
        runBlocking { graph.modelFiles().warmUp() }
        model.answer = { _, _ -> """{"snooze_minutes": 45.0}""" }
        ringingAlarm("Pay fees", Duration.ofHours(10))
        waitFor("Snooze 45m")
        click("Snooze 45m")
        waitUntil("the next reminder") {
            runBlocking { graph.tasks().getAllScheduledReminders() }.any { Duration.between(Instant.now(), it.scheduledTime).toMinutes() in 43..45 }
        }
    }

    @Test
    fun aSnoozeSuggestionNeverHoldsUpAnAnswer() {
        runBlocking { graph.modelFiles().warmUp() }
        model.replyGate = CountDownLatch(1)
        val task = ringingAlarm("Pay fees", Duration.ofHours(10))
        click("Done")
        waitUntil("it to be done") { runBlocking { graph.tasks().getTask(task.id) }!!.status == TaskStatus.COMPLETED }
    }

    @Test
    fun splittingUsesTheModelsParts() {
        model.answer = { instructions, _ -> if ("sub-tasks" in instructions) """{"first_title":"Outline the report","first_effort_minutes":60,"second_title":"Write it up","second_effort_minutes":"120"}""" else "" }
        ringingAlarm("Write the report", Duration.ofDays(4), effort = 180)
        click("Split in two")
        waitUntil("two parts") { openTasks().map { it.title }.toSet() == setOf("Outline the report", "Write it up") }
        val first = openTasks().first { it.title == "Outline the report" }.deadline.atZone(ist)
        assertThat(first.minute).isEqualTo(0)
        assertThat(first.hour).isAtLeast(8)
    }

    @Test
    fun splittingDoesNotHaveToWaitForTheModel() {
        model.replyGate = CountDownLatch(1)
        ringingAlarm("Write the report", Duration.ofDays(4), effort = 180)
        click("Split in two")
        waitFor("Splitting...")
        stopWaiting()
        waitUntil("two parts") { openTasks().map { it.title }.toSet() == setOf("Write the report, part 1", "Write the report, part 2") }
    }

    @Test
    fun changingTheDeadlineDoesNotHaveToWaitForTheModel() {
        model.replyGate = CountDownLatch(1)
        val task = ringingAlarm("Pay fees", Duration.ofMinutes(20))
        click("Change deadline")
        waitFor("Finding a time...")
        waitFor("Pick a time")
        back()
        waitFor("Change deadline")
        model.replyGate.countDown()
        model.answer = { _, _ -> """{"new_deadline":"${inDays(1, 11).toOffsetDateTime()}"}""" }
        click("Change deadline")
        waitFor("Move to", substring = true)
        compose.onNodeWithText("Move to", substring = true).performClick()
        waitUntil("the move") { runBlocking { graph.tasks().getTask(task.id) }!!.deadline == inDays(1, 11).toInstant() }
    }
}
