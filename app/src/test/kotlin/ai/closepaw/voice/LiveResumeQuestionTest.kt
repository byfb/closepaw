package ai.closepaw.voice

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.*
import org.junit.Test

class LiveResumeQuestionTest {
    private val question = LiveResumeQuestion(LiveContextStore.RecentCall("last", 1, 1000))
    private val partial = Json.parseToJsonElement("""{"type":"input_transcript.added","item":{"text":"...s"}}""").jsonObject
    private val delegate = Json.parseToJsonElement("""{"type":"delegation.created","item":{"id":"early"}}""").jsonObject

    private fun turn(role: String, transcript: String) = buildJsonObject {
        put("type", "turn.done")
        putJsonObject("turn") { put("role", role); put("transcript", transcript) }
    }

    @Test fun `silence model speech and partial confirmations cannot release a worker`() {
        question.announced = true
        for (event in listOf(turn("assistant", "yes"), turn("user", " "), partial, delegate)) {
            assertThat(question.receive(event)).isNull()
        }
        val yes = question.receive(turn("user", "繼續。"))!!
        assertThat(yes.choice).isEqualTo(LiveResumeQuestion.Choice.CONTINUE)
        assertThat(yes.earlyDelegations).isEmpty()
    }

    @Test fun `a reply started before the question or replayed after reconnect cannot opt in`() {
        assertThat(question.receive(turn("user", "yes"))).isNull()
        question.receive(partial)
        question.announced = true
        assertThat(question.receive(turn("user", "yes"))).isNull()
        question.resetConnection()
        assertThat(question.receive(turn("user", "好呀"))).isNull()
        question.announced = true
        for (answer in listOf("好呀", "我想繼續", "Yes, please continue.")) {
            assertThat(question.receive(turn("user", answer))!!.choice).isEqualTo(LiveResumeQuestion.Choice.CONTINUE)
        }
    }

    @Test fun `declining in Cantonese Mandarin or English always drops queued actions`() {
        question.announced = true
        for (answer in listOf("唔使。", "不用", "No thanks!", "開始新對話")) {
            question.receive(partial)
            question.receive(delegate)
            val result = question.receive(turn("user", answer))!!
            assertThat(result.choice).isEqualTo(LiveResumeQuestion.Choice.START_NEW)
            assertThat(result.earlyDelegations).isEmpty()
        }
    }

    @Test fun `a new request only carries delegations for the user's present speech`() {
        question.receive(delegate)
        assertThat(question.receive(turn("user", "Open Settings"))!!.earlyDelegations).isEmpty()
        question.receive(partial)
        question.receive(delegate)
        val fresh = question.receive(turn("user", "唔好繼續，幫我開設定"))!!
        assertThat(fresh.choice).isEqualTo(LiveResumeQuestion.Choice.NEW_REQUEST)
        assertThat(fresh.earlyDelegations).containsExactly(delegate)
        assertThat(question.receive(turn("user", "Continue playing my music"))!!.choice).isEqualTo(LiveResumeQuestion.Choice.NEW_REQUEST)
    }
}
