package ai.closepaw.voice

import ai.closepaw.protocol.*
import android.content.SharedPreferences
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import org.junit.Test

class LiveContextStoreTest {
    private fun prefs(): SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putString(any(), any()) } answers { values[firstArg()] = secondArg<String?>(); editor }
        every { editor.putLong(any(), any()) } answers { values[firstArg()] = secondArg<Long>(); editor }
        every { editor.remove(any()) } answers { values.remove(firstArg<String>()); editor }
        return mockk<SharedPreferences> {
            every { edit() } returns editor
            every { getLong(any(), any()) } answers { values[firstArg()] as? Long ?: secondArg() }
            every { getString(any(), any()) } answers { values[firstArg()] as? String ?: secondArg() }
        }
    }

    @Test fun `reconnecting the same call restores voice context and the latest worker result`() {
        val prefs = prefs()
        val voice = LiveContextStore(prefs)
        val record = voice.begin(null, "first call")
        voice.saveVoice(record.epoch, "Use the family shopping list.", listOf("user" to "Find the milk."))
        voice.attachChat(record.epoch, "chat-a")
        val agent = LiveContextStore(prefs)
        agent.recordAgentEvent(TaskStarted(SessionId("chat-a"), 1, "task", "Find milk"), "first call")
        agent.recordAgentEvent(TaskCompleted(SessionId("chat-a"), 2, "task", "Milk is on the list", TaskOutcome.GOAL_ACHIEVED), "first call")
        val restored = LiveContextStore(prefs).begin("chat-a", "first call").snapshot
        assertThat(restored.brief).isEqualTo("Use the family shopping list.")
        assertThat(restored.turns).containsExactly("user" to "Find the milk.")
        assertThat(restored.taskUpdate).contains("Milk is on the list")
        assertThat(restored.prompt("Idle")).contains("Do not repeat earlier actions")
    }

    @Test fun `starting again in the same chat ignores an abandoned task and its late updates`() {
        val prefs = prefs()
        val store = LiveContextStore(prefs)
        val firstCall = LiveConversation()
        val first = store.begin(null, firstCall.callId)
        store.attachChat(first.epoch, "chat-a")
        store.saveVoice(first.epoch, "Open the music app", listOf("assistant" to "Which app?"))
        store.recordAgentEvent(TaskStarted(SessionId("chat-a"), 1, "task", "Open the music app"), firstCall.callId)
        store.recordAgentEvent(AskUser(SessionId("chat-a"), 2, AskUserType.VOICE_QUESTION, "Try again?", "ask"), firstCall.callId)
        assertThat(store.loadForCall(firstCall.callId)!!.question).isEqualTo("Try again?")

        val secondCall = LiveConversation()
        val next = LiveContextStore(prefs).begin("chat-a", secondCall.callId)
        secondCall.restore(next.snapshot)
        store.attachChat(first.epoch, "chat-a")
        store.saveVoice(first.epoch, "Late transcript", listOf("assistant" to "Trying again"))
        store.recordAgentEvent(TaskCompleted(SessionId("chat-a"), 3, "task", "Still missing", TaskOutcome.TASK_IMPOSSIBLE), firstCall.callId)
        assertThat(store.loadForCall(firstCall.callId)).isNull()
        assertThat(store.loadForCall(secondCall.callId)).isEqualTo(LiveContextSnapshot(chatId = "chat-a"))
        assertThat(secondCall.initialBrief).isEmpty()
        assertThat(secondCall.historySnapshot()).isEmpty()
    }

    @Test fun `a legacy handoff without a call id is never restored by a new call`() {
        val prefs = prefs()
        prefs.edit().putString("snapshot", LiveContextSnapshot(chatId = "chat-a", taskRequest = "Open the old app").encode()).apply()
        val restored = LiveContextStore(prefs).begin("chat-a", LiveConversation().callId)
        assertThat(restored.snapshot).isEqualTo(LiveContextSnapshot(chatId = "chat-a"))
    }

    @Test fun `clearing prevents late voice or worker writes from restoring old context`() {
        val store = LiveContextStore(prefs())
        val record = store.begin("chat-a", "call")
        store.clear()
        store.saveVoice(record.epoch, "Old context", listOf("user" to "Old request"))
        store.recordAgentEvent(TaskCompleted(SessionId("chat-a"), 1, "task", "Old result", TaskOutcome.GOAL_ACHIEVED), "call")
        assertThat(store.loadForCall("call")).isNull()
        assertThat(store.begin(null, "call").snapshot.hasContext).isFalse()
    }

    @Test fun `different chats never inherit an earlier chat's voice memory`() {
        val store = LiveContextStore(prefs())
        val old = store.begin("chat-a", "call")
        store.saveVoice(old.epoch, "Context A", emptyList())
        val next = store.begin("chat-b", "call")
        store.saveVoice(old.epoch, "Late A", emptyList())
        assertThat(next.snapshot.hasContext).isFalse()
        val snapshot = store.loadForCall("call")!!
        assertThat(snapshot.chatId).isEqualTo("chat-b")
        assertThat(snapshot.brief).isEmpty()
    }

    @Test fun `stale voice save cannot overwrite a newer worker update`() {
        val store = LiveContextStore(prefs())
        val record = store.begin("chat-a", "call")
        store.recordAgentEvent(TaskCompleted(SessionId("chat-a"), 1, "task", "Finished", TaskOutcome.GOAL_ACHIEVED), "call")
        store.saveVoice(record.epoch, "Background", listOf("assistant" to "I am working"))
        assertThat(store.loadForCall("call")!!.taskUpdate).contains("Finished")
    }

    @Test fun `restored conversation retains initial brief and requires fresh speech before delegation`() {
        val original = LiveConversation()
        original.receive("""{"type":"turn.done","turn":{"role":"user","transcript":"My favorite color is blue"}}""")
        val snapshot = LiveContextSnapshot(brief = original.initialBrief, turns = original.historySnapshot())
        val restored = LiveConversation().apply { restore(LiveContextSnapshot.decode(snapshot.encode())!!) }
        assertThat(restored.initialBrief).contains("blue")
        val delegation = """{"type":"delegation.created","item":{"type":"delegation","target":"client","id":"old","content":[{"type":"input_text","text":"Repeat the old action"}]}}"""
        assertThat(restored.receive(delegation)).isNull()
    }

    @Test fun `long contexts stay bounded and malformed saved data is ignored`() {
        val original = LiveContextSnapshot(brief = "b".repeat(10_000), turns = List(50) { "user" to "t".repeat(6000) })
        val restored = LiveContextSnapshot.decode(original.encode())!!
        assertThat(restored.brief.length).isEqualTo(3000)
        assertThat(restored.turns.sumOf { it.second.length }).isAtMost(8000)
        assertThat(restored.turns.size).isAtMost(12)
        assertThat(LiveContextSnapshot.decode("not json")).isNull()
    }

    @Test fun `offer is measured from the manual start including the ten minute boundary`() {
        val prefs = prefs()
        val store = LiveContextStore(prefs)
        val start = 500_000L
        val original = store.begin("chat", "old", start)
        store.saveVoice(original.epoch, "Open Music", emptyList())
        store.begin("chat", "old", start + 590_000) // Same-call recovery.
        store.recordAgentEvent(TaskStarted(SessionId("chat"), 1, "task", "Open Music"), "old")
        val reopened = LiveContextStore(prefs)
        assertThat(reopened.recentCall(start - 1, "chat")).isNull()
        assertThat(reopened.recentCall(start + 600_000, "chat")?.callId).isEqualTo("old")
        assertThat(reopened.recentCall(start + 600_001, "chat")).isNull()
        assertThat(reopened.recentCall(start + 20, "different")).isNull()
    }

    @Test fun `only accepting the offer renews the window and returns the latest worker status`() {
        val store = LiveContextStore(prefs())
        val first = store.begin("chat", "call", 1_000)
        store.saveVoice(first.epoch, "Open Music", emptyList())
        val offer = store.recentCall(600_000, "chat")!!
        assertThat(store.recentCall(601_001, null)).isNull() // An unanswered offer does not renew the window.
        store.recordAgentEvent(TaskCompleted(SessionId("chat"), 1, "task", "Opened", TaskOutcome.GOAL_ACHIEVED), "call")
        val resumed = store.resume(offer, "chat")!!
        assertThat(resumed.snapshot.taskUpdate).contains("Opened")
        store.saveVoice(first.epoch, "late write", emptyList())
        assertThat(store.loadForCall("call")!!.brief).isEqualTo("Open Music")
        assertThat(store.recentCall(1_200_000, "chat")).isNotNull()
        assertThat(store.resume(offer, "chat")).isNull()
    }

    @Test fun `a cleared replaced or different chat invalidates consent`() {
        val store = LiveContextStore(prefs())
        val record = store.begin("chat", "call", 1_000)
        store.saveVoice(record.epoch, "Open Music", emptyList())
        val offer = store.recentCall(2_000, "chat")!!
        assertThat(store.resume(offer, "other-chat")).isNull()
        store.clear()
        assertThat(store.resume(offer, null)).isNull()
        val replacement = store.begin("chat", "new-call", 3_000)
        store.saveVoice(replacement.epoch, "New topic", emptyList())
        assertThat(store.resume(offer, "chat")).isNull()
        assertThat(store.loadForCall("new-call")!!.brief).isEqualTo("New topic")
    }

    @Test fun `empty calls assistant greetings and old records without start times are ineligible`() {
        val prefs = prefs()
        val store = LiveContextStore(prefs)
        val record = store.begin(null, "call", 1_000)
        assertThat(store.recentCall(2_000, null)).isNull()
        store.saveVoice(record.epoch, "", listOf("assistant" to "Hello"))
        assertThat(store.recentCall(2_000, null)).isNull()
        store.saveVoice(record.epoch, "", listOf("user" to "A question"))
        assertThat(store.recentCall(2_000, null)).isNotNull()
        prefs.edit().remove("started_at").apply()
        assertThat(store.recentCall(2_000, null)).isNull()
    }

    @Test fun `confirmed retry belongs to the offered failed task and checks what the user already did`() {
        val store = LiveContextStore(prefs())
        val chat = SessionId("chat")
        store.begin(chat.value, "call", 1_000)
        store.recordAgentEvent(TaskStarted(chat, 1, "old", "Open Music"), "call")
        store.recordAgentEvent(TaskCompleted(chat, 2, "old", "App missing", TaskOutcome.TASK_IMPOSSIBLE), "call")
        val offer = store.recentCall(2_000, chat.value)!!
        assertThat(offer.unfinishedTaskId).isEqualTo("old")
        val accepted = store.resume(offer, chat.value)!!
        val input = store.attachUnfinishedTask("call", "old", accepted.epoch, chat.value)!!.continuationInput()
        assertThat(input).startsWith("Open Music\n")
        assertThat(input).contains("Check the current phone state first")
        assertThat(input).contains("App missing")
        store.recordAgentEvent(TaskStarted(chat, 3, "different", "Another request"), "call")
        assertThat(store.attachUnfinishedTask("call", "old", accepted.epoch, chat.value)).isNull()
    }

    @Test fun `a task finished or stopped during the offer can be discussed without restarting it`() {
        for (outcome in listOf(TaskOutcome.GOAL_ACHIEVED, TaskOutcome.USER_STOPPED)) {
            val store = LiveContextStore(prefs())
            val chat = SessionId("chat")
            store.begin(chat.value, "call", 1_000)
            store.recordAgentEvent(TaskStarted(chat, 1, "old", "Open Music"), "call")
            val offer = store.recentCall(2_000, chat.value)!!
            store.recordAgentEvent(TaskCompleted(chat, 2, "old", "Finished", outcome), "call")
            val saved = store.resume(offer, chat.value)!!
            assertThat(saved.snapshot.outcome).isEqualTo(outcome)
            assertThat(saved.snapshot.unfinishedTaskId).isNull()
            assertThat(store.attachUnfinishedTask("call", "old", saved.epoch, "other-chat")).isNull()
            assertThat(store.loadForCall("call")!!.chatId).isEqualTo(chat.value)
        }
    }

    @Test fun `a text task in the same worker cannot become the previous voice action`() {
        val store = LiveContextStore(prefs())
        val chat = SessionId("chat")
        store.begin(chat.value, "call", 1_000)
        store.recordAgentEvent(TaskStarted(chat, 1, "voice", "Open Music"), "call")
        store.recordAgentEvent(TaskCompleted(chat, 2, "voice", "Opened", TaskOutcome.GOAL_ACHIEVED), "call")
        store.recordAgentEvent(TaskStarted(chat, 3, "typed", "Open Settings"), "call", fromLiveVoice = false)
        val offer = store.recentCall(2_000, chat.value)!!
        assertThat(offer.unfinishedTaskId).isNull()
        assertThat(store.resume(offer, chat.value)!!.snapshot.taskRequest).isEqualTo("Open Music")
    }
}
