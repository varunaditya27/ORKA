package com.orka.app

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.orka.core.testing.hasText
import com.orka.core.testing.waitUntilTextExists
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityFlowTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun onboardingCompletesWhenVisible_andCaptureIsReady() {
        ensureCaptureRouteReady()
        composeRule.onNodeWithText("Next", useUnmergedTree = true)
            .assert(hasText("Next"))
    }

    @Test
    fun taskLifecycle_createRescheduleComplete_andArchiveReflectsTask() {
        val taskTitle = "E2E task ${System.currentTimeMillis()}"

        createTaskAndOpenDetail(taskTitle)

        composeRule.onNodeWithText("Suggest a time", useUnmergedTree = true).performClick()
        // The actions are disabled while a reschedule is running, which the model can stretch.
        composeRule.waitUntil(90_000) {
            composeRule.onAllNodesWithText("Moved", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Mark done", useUnmergedTree = true).performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Marked done", substring = true).fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithText("Archive", useUnmergedTree = true).performClick()
        composeRule.waitUntilTextExists("Archive")
        composeRule.waitUntilTextExists(taskTitle)
        composeRule.onNodeWithText(taskTitle, useUnmergedTree = true)
            .assert(hasText(taskTitle))
    }

    @Test
    fun topLevelNavigation_settingsAndDiagnosticsSurfacesRender() {
        ensureCaptureRouteReady()
        composeRule.onNodeWithContentDescription("Close").performClick()

        composeRule.onNodeWithText("Settings", useUnmergedTree = true).performClick()
        composeRule.waitUntilTextExists("Smart timing")

        composeRule.onNodeWithText("Alarm check", useUnmergedTree = true).performClick()
        composeRule.waitUntilTextExists("Alarm check")
        composeRule.onNode(hasText("Next alarm", substring = true), useUnmergedTree = true)
            .assert(hasText("Next alarm", substring = true))

        composeRule.onNodeWithText("Tasks", useUnmergedTree = true).performClick()
        composeRule.waitUntilTextExists("Tasks")
    }

    private fun ensureCaptureRouteReady() {
        composeRule.waitForIdle()

        if (composeRule.onAllNodesWithText("Skip for now", substring = true).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithText("Ring on time", useUnmergedTree = true)
                .assert(hasText("Ring on time"))
            composeRule.onNodeWithText("Skip for now", substring = true, useUnmergedTree = true).performClick()
        }

        composeRule.waitUntilTextExists("Archive")
        composeRule.onNodeWithContentDescription("New task").performClick()
        composeRule.waitUntilTextExists("Next")
    }

    private fun createTaskAndOpenDetail(taskTitle: String) {
        ensureCaptureRouteReady()

        val input = "$taskTitle by tomorrow evening"
        composeRule.onAllNodes(hasSetTextAction()).onFirst().performTextClearance()
        composeRule.onAllNodes(hasSetTextAction()).onFirst().performTextInput(input)
        composeRule.onNodeWithText("Next", useUnmergedTree = true).performClick()

        composeRule.waitUntilTextExists("Save task")
        composeRule.onNodeWithText("Save task", useUnmergedTree = true).performClick()

        composeRule.waitUntilTextExists("Mark done")
        composeRule.onNodeWithText(taskTitle, useUnmergedTree = true)
            .assert(hasText(taskTitle))
    }
}
