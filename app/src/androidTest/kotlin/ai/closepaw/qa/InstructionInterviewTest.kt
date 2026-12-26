package ai.closepaw.qa

import ai.closepaw.llm.InstructionInterview
import ai.closepaw.protocol.CustomInstructions
import ai.closepaw.protocol.LLMBackendType
import ai.closepaw.ui.settings.CustomInstructionsSettingsPage
import ai.closepaw.ui.theme.ClosePawTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstructionInterviewTest {
    @get:Rule val compose = createComposeRule()
    private var saved: Pair<String, String>? = null

    private fun click(label: String) = compose.onNodeWithText(label).performScrollTo().performClick()
    private fun open(model: InstructionInterview?, live: String = "", core: String = "") {
        compose.setContent {
            ClosePawTheme {
                CustomInstructionsSettingsPage(
                    liveInstructions = live, coreInstructions = core, interviewer = model,
                    onSave = { a, b -> saved = a to b }, onBack = {}, onClose = {},
                )
            }
        }
    }

    @Test fun settingsEntryIsOptionalAndClosingPreservesUnsavedManualEdits() {
        compose.setContent { TestSettingsSheet(llmBackend = LLMBackendType.LOCAL) }
        click("Custom instructions")
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("Already typed")
        click("Let AI draft my instructions")
        compose.onNodeWithText("Continue").assertIsNotEnabled()
        compose.onNodeWithText("Using built-in questions on this device.").assertExists()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Already typed").assertExists()
        compose.onNodeWithText("Save").assertIsEnabled()
    }

    @Test fun adaptiveQuestionsFillBothEditorsAndSaveOnlyAfterReview() {
        val inputs = mutableListOf<String>()
        open(InstructionInterview("Test model") { _, input ->
            inputs.add(input)
            when (inputs.size) {
                1 -> """{"question":"Which task?","suggestions":["Check meetings","Read messages"]}"""
                2 -> """{"question":"When may I move meetings?"}"""
                else -> """{"live":"Be concise.","core":"Ask before moving meetings."}"""
            }
        }, live = "Old voice", core = "Old task")
        click("Let AI draft my instructions")
        click("Lead with the answer and keep it short.")
        click("Continue")
        click("Check meetings")
        click("Continue")
        compose.onNodeWithText("When may I move meetings?").assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("Only after asking")
        click("Create draft")
        compose.onNodeWithText("Old voice\nBe concise.").assertExists()
        compose.onNodeWithText("Old task\nAsk before moving meetings.").assertExists()
        assertNull(saved)
        assertEquals(3, inputs.size)
        assertTrue(inputs.none { it.contains("Old voice") || it.contains("Old task") })
        assertTrue(inputs.last().contains("Check meetings"))
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Revised voice")
        click("Save")
        compose.runOnIdle { assertEquals("Revised voice" to "Old task\nAsk before moving meetings.", saved) }
    }

    @Test fun failureFallsBackOnceAndUndoRestoresBothFields() {
        var count = 0
        open(InstructionInterview("Unavailable") { _, _ -> count++; error("offline") }, live = "Keep me", core = "Keep this")
        click("Let AI draft my instructions")
        click("Lead with the answer and keep it short.")
        click("Continue")
        compose.onNodeWithText("AI is unavailable.", substring = true).assertExists()
        click("Check my calendar and flag conflicts.")
        click("Continue")
        click("Check before making any changes.")
        click("Create draft")
        compose.onNodeWithText("Keep me\nLead with the answer and keep it short.").assertExists()
        compose.onNodeWithText("Check before making any changes.", substring = true).assertExists()
        click("Undo draft")
        compose.onNodeWithText("Keep me").assertExists()
        compose.onNodeWithText("Keep this").assertExists()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        assertEquals(1, count)
        assertNull(saved)
    }

    @Test fun cancellationStopsPendingRequestAndRetainsAnswer() {
        var cancelled = false
        open(InstructionInterview("Test model") { _, _ ->
            try { awaitCancellation() } finally { cancelled = true }
        })
        click("Let AI draft my instructions")
        compose.onNode(hasSetTextAction()).performTextInput("Answer in Cantonese")
        click("Continue")
        click("Cancel")
        compose.onNodeWithText("Answer in Cantonese").assertExists()
        compose.onNodeWithText("Continue").assertIsEnabled()
        compose.runOnIdle { assertTrue(cancelled); assertNull(saved) }
    }

    @Test fun backRestoresAnswersAndOversizedDraftCannotTruncateSavedText() {
        val original = "x".repeat(CustomInstructions.MAX_LENGTH)
        open(null, live = original)
        click("Let AI draft my instructions")
        compose.onNode(hasSetTextAction()).performTextInput("Use French")
        click("Continue")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Use French").assertExists()
        click("Continue")
        click("Check my calendar and flag conflicts.")
        click("Continue")
        click("Check before making any changes.")
        click("Create draft")
        compose.onNodeWithText("character limit", substring = true).assertExists()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        click("Undo draft")
        compose.onNodeWithText(original).assertExists()
        assertNull(saved)
    }
}
