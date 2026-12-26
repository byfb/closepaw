package ai.closepaw.llm

import ai.closepaw.llm.InterviewReply.Draft
import ai.closepaw.llm.InterviewReply.Question
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.junit.Test

class InstructionInterviewTest {
    private val turns = listOf(
        InterviewTurn("How should I speak?", "Be brief. Use \"HK\" time."),
        InterviewTurn("Which tasks?", "Check appointments."),
        InterviewTurn("Ask when?", "Never change an appointment without asking."),
    )

    @Test fun followUpReceivesOnlyTheAnsweredTurnsAndTargetLanguage() = runTest {
        val model = InstructionInterview("test") { prompt, input ->
            assertThat(prompt).contains("zh-Hant")
            assertThat(prompt).doesNotContain("HK")
            assertThat(Json.decodeFromString<List<InterviewTurn>>(input)).isEqualTo(turns.take(1))
            """{"question":" Which tasks? ","suggestions":["", " Meetings ", "Meetings", "Mail", "More"]}"""
        }
        assertThat(model.next(turns.take(1), "zh-Hant"))
            .isEqualTo(Question("Which tasks?", listOf("Meetings", "Mail")))
    }

    @Test fun thirdAnswerRequestsSeparateDraftsAndPreservesRestrictions() = runTest {
        val model = InstructionInterview("test") { prompt, input ->
            assertThat(prompt).contains("explicit answers")
            assertThat(Json.decodeFromString<List<InterviewTurn>>(input)).isEqualTo(turns)
            """{"live":" Be brief. ","core":"Ask before changing an appointment."}"""
        }
        assertThat(model.next(turns, "en")).isEqualTo(Draft("Be brief.", "Ask before changing an appointment."))
    }

    @Test fun invalidOutputOrTransportErrorFallsBackWithoutPartialDrafts() = runTest {
        for (output in listOf("invalid", "{}", """{"live":"ok","core":""}""",
            """{"live":"ok","core":"${"x".repeat(2401)}"}""", """{"question":"Next?"}""")) {
            val model = InstructionInterview("test") { _, _ -> output }
            assertThat(model.next(turns, "en")).isNull()
        }
        val broken = InstructionInterview("test") { _, _ -> error("offline") }
        assertThat(broken.next(turns.take(1), "en")).isNull()
        val premature = InstructionInterview("test") { _, _ -> """{"live":"a","core":"b"}""" }
        assertThat(premature.next(turns.take(2), "en")).isNull()
    }

    @Test fun timeoutFallsBackButNavigationCancellationPropagates() = runTest {
        val hanging = InstructionInterview("test") { _, _ -> awaitCancellation() }
        assertThat(hanging.next(turns, "en")).isNull()
        val cancelled = InstructionInterview("test") { _, _ -> throw CancellationException("left page") }
        try {
            cancelled.next(turns, "en")
            error("Expected cancellation")
        } catch (expected: CancellationException) {
            assertThat(expected.message).isEqualTo("left page")
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun slowTransportCleanupDoesNotDelayTheNextQuestion() = runTest {
        val stalled = InstructionInterview("test") { _, _ ->
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { delay(18_000) }
            }
        }
        assertThat(stalled.next(turns.take(1), "en")).isNull()
        assertThat(testScheduler.currentTime).isEqualTo(20_000L)
    }

    @Test fun draftPreservesManualTextAndCanBeAppliedAgainWithoutDuplication() {
        val original = Draft("  Original.\n", "x".repeat(12_000))
        val added = Draft("Be brief.", "Check first.")
        val result = added.appendTo(original)
        assertThat(result).isEqualTo(Draft("  Original.\nBe brief.", original.core + "\nCheck first."))
        assertThat(added.appendTo(result)).isEqualTo(result)
        assertThat(Draft("call.", "").appendTo(Draft("Never call.", "")).live)
            .isEqualTo("Never call.\ncall.")
    }

    @Test fun streamingIsTextOnlyAndDiscardsFailedAttemptDeltas() = runTest {
        val client = mockk<LLMClient>()
        every { client.chatWithToolsStreaming("prompt", match { it.size == 1 }, emptyList(), "chosen") } returns flowOf(
            LLMStreamEvent.Created("old"),
            LLMStreamEvent.TextDelta("discard this"),
            LLMStreamEvent.Created("fresh"),
            LLMStreamEvent.TextDelta("new "),
            LLMStreamEvent.TextDelta("question"),
            LLMStreamEvent.Completed,
        )
        assertThat(InstructionInterview.completeText(client, "chosen", "prompt", "answer")).isEqualTo("new question")
    }
}
