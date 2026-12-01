package ai.closepaw.history

import ai.closepaw.history.model.ContentBlockRecord
import ai.closepaw.history.model.MessageRecord
import ai.closepaw.history.model.SessionRecord
import ai.closepaw.history.storage.SessionStorage
import android.content.Context
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatHistoryReaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val storage by lazy {
        val context = mockk<Context>()
        every { context.filesDir } returns folder.root
        SessionStorage(context)
    }
    private var current: String? = "current"
    private val reader by lazy { ChatHistoryReader(storage) { current } }

    private suspend fun save(id: String, time: Long, vararg messages: MessageRecord, title: String? = null) {
        val fileName = storage.generateFileName(id)
        storage.writeSession(fileName, SessionRecord(id, time, time, messages.toList(), summary = title)).getOrThrow()
        check(storage.getSessionFile(fileName).setLastModified(time))
    }

    @Test fun `lists other sessions newest first across pages and skips unreadable records`() = runTest {
        for (index in 1..10) {
            save("chat-$index", index * 1000L, MessageRecord.User("q", 0, "Topic $index"))
        }
        save("current", 12_000, title = "active")
        storage.getSessionFile("session-broken.json").writeText("{")
        storage.getSessionFile("context-private.json").writeText("{}")
        val first = reader.listSessions(0)
        assertThat(first.results.map { it.title }).containsExactlyElementsIn((10 downTo 3).map { "Topic $it" }).inOrder()
        assertThat(first.results.first().updatedAt).isEqualTo("1970-01-01T00:00:10Z")
        val second = reader.listSessions(requireNotNull(first.nextOffset))
        assertThat(second.results.map { it.sessionId }).containsExactly("chat-2", "chat-1").inOrder()
        assertThat(second.nextOffset).isNull()
        assertThat(reader.listSessions(Int.MAX_VALUE).results).isEmpty()
    }

    @Test fun `matches visible messages with attribution and context around a late match`() = runTest {
        save("current", 2000, MessageRecord.User("q", 0, "Match active"))
        save("other", 1000,
            MessageRecord.User("q", 4, "Match 我的偏好"),
            MessageRecord.Agent("a", 8, listOf(
                ContentBlockRecord.Text("match legacy reply"),
                ContentBlockRecord.Thought("match reasoning"),
                ContentBlockRecord.Action("action", "shell", "match command", "success", "match output"),
                ContentBlockRecord.FinalText("x".repeat(500) + "MATCH final reply")
            ), isComplete = true),
            title = "Earlier discussion"
        )
        val results = reader.search("match", null, 0).results
        assertThat(results.map { it.role }).containsExactly("assistant", "assistant", "user").inOrder()
        assertThat(results.first().excerpt).endsWith("MATCH final reply")
        assertThat(results.first().excerpt.length).isAtMost(242)
        assertThat(results.first().timestamp).isEqualTo("1970-01-01T00:00:00.008Z")
        assertThat(results.map { it.sessionId }.distinct()).containsExactly("other")
        assertThat(reader.search("偏好", null, 0).results.single().excerpt).isEqualTo("Match 我的偏好")
        assertThat(reader.search("reasoning", null, 0).results).isEmpty()
        assertThat(reader.search("command", null, 0).results).isEmpty()
        assertThat(reader.search("output", null, 0).results).isEmpty()
        assertThat(reader.search("discussion", null, 0).results.single().role).isEqualTo("summary")
        assertThat(reader.listSessions(0).results.single().title).isEqualTo("Earlier discussion")
    }

    @Test fun `pages matching excerpts in a chat without repeating its derived summary`() = runTest {
        val messages = (1..10).map { MessageRecord.User("m$it", it.toLong(), "Message $it") }
        save("older", 1000, *messages.toTypedArray(), title = "Message 1")
        val first = reader.search("Message", "older", 0)
        val last = reader.search("Message", "older", requireNotNull(first.nextOffset))
        assertThat((first.results + last.results).map { it.excerpt })
            .containsExactlyElementsIn((10 downTo 1).map { "Message $it" }).inOrder()
        assertThat(last.nextOffset).isNull()
    }

    @Test fun `session scoped browsing follows resume and deletion`() = runTest {
        save("one", 1000, MessageRecord.User("q", 1, "first"))
        save("two", 2000, MessageRecord.User("q", 2, "second"))
        assertThat(reader.search("", "one", 0).results.single().excerpt).isEqualTo("first")
        assertThat(reader.search("second", "one", 0).results).isEmpty()
        assertThat(reader.search("", "../one", 0).results).isEmpty()
        current = "one"
        assertThat(reader.search("", "one", 0).results).isEmpty()
        storage.deleteSessionPair(storage.listSessionFiles().first().name).getOrThrow()
        assertThat(reader.listSessions(0).results).isEmpty()
        current = null
        assertThat(reader.search("first", null, 0).results).isEmpty()
    }
}
