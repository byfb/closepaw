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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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

    private suspend fun save(
        id: String, time: Long, vararg messages: MessageRecord, title: String? = null,
        fileName: String = storage.generateFileName(id),
    ): String {
        storage.writeSession(fileName, SessionRecord(id, time, time, messages.toList(), summary = title)).getOrThrow()
        check(storage.getSessionFile(fileName).setLastModified(time))
        return fileName
    }

    @Test fun `lists only other session IDs newest first and skips unreadable records`() = runTest {
        for (index in 1..10) save("chat-$index", index * 1000L, MessageRecord.User("q", 0, "Topic $index"))
        save("current", 12_000, title = "active")
        storage.getSessionFile("session-broken.json").writeText("{")
        storage.getSessionFile("context-private.json").writeText("{}")
        val first = reader.listSessions(0)
        assertThat(first.results).containsExactlyElementsIn((10 downTo 3).map { "chat-$it" }).inOrder()
        val second = reader.listSessions(requireNotNull(first.nextOffset))
        assertThat(second.results).containsExactly("chat-2", "chat-1").inOrder()
        assertThat(second.nextOffset).isNull()
        assertThat(reader.listSessions(Int.MAX_VALUE).results).isEmpty()
    }

    @Test fun `search pages matching sessions with one short preview and a cursor to the latest match`() = runTest {
        val messages = listOf(
            MessageRecord.User("u", 1, "Tea with lunch"),
            MessageRecord.Agent("a", 2, listOf(ContentBlockRecord.Text("x".repeat(200) + "TEA for two")), true),
        )
        for (index in 1..6) save("chat-$index", index * 1000L, *messages.toTypedArray())
        storage.writeSession("session-legacy.json", SessionRecord("chat-1", 0, 0, messages)).getOrThrow()
        check(storage.getSessionFile("session-legacy.json").setLastModified(500))
        save("current", 10_000, *messages.toTypedArray())
        val first = reader.search("tea", null, 0)
        assertThat(first.results.map { it.sessionId }).containsExactly("chat-6", "chat-5", "chat-4", "chat-3").inOrder()
        val hit = first.results.first()
        assertThat(hit.preview).endsWith("TEA for two")
        assertThat(hit.preview.length).isAtMost(50)
        assertThat(reader.readChat(hit.sessionId, hit.cursor).messages.single().role).isEqualTo("assistant")
        val next = reader.search("tea", null, requireNotNull(first.nextOffset))
        assertThat(next.results.map { it.sessionId }).containsExactly("chat-2", "chat-1").inOrder()
        assertThat(next.nextOffset).isNull()
        assertThat(reader.search("tea", "chat-3", 0).results.single().sessionId).isEqualTo("chat-3")
    }

    @Test fun `reads visible quotes with attribution and omits reasoning and tool activity`() = runTest {
        save("earlier", 1000, MessageRecord.User("q", 4, "我的偏好"),
            MessageRecord.Agent("a", 8, listOf(
                ContentBlockRecord.Text("Earlier response"),
                ContentBlockRecord.Thought("hidden reasoning"),
                ContentBlockRecord.Action("a", "shell", "hidden command", "success", "hidden output"),
                ContentBlockRecord.FinalText("Final response"),
            ), true), title = "My saved summary")
        val page = reader.readChat("earlier", null)
        assertThat(page.messages.map { it.role }).containsExactly("summary", "user", "assistant", "assistant").inOrder()
        assertThat(page.messages.map { it.text })
            .containsExactly("My saved summary", "我的偏好", "Earlier response", "Final response").inOrder()
        assertThat(page.messages.last().timestamp).isEqualTo("1970-01-01T00:00:00.008Z")
        assertThat(page.olderCursor).isNull()
        assertThat(page.newerCursor).isNull()
        assertThat(reader.search("hidden", null, 0).results).isEmpty()
        val hit = reader.search("saved", null, 0).results.single()
        assertThat(reader.readChat(hit.sessionId, hit.cursor).messages.first().role).isEqualTo("summary")
    }

    @Test fun `list search and read use the newest stored copy even when a legacy file is replaced`() = runTest {
        save("one", 1000, MessageRecord.User("u", 1, "tea before"))
        val legacy = save("two", 2000, MessageRecord.User("u", 2, "coffee"), fileName = "session-archive.json")
        assertThat(reader.listSessions(0).results).containsExactly("two", "one").inOrder()
        save("one", 3000, MessageRecord.User("u", 3, "tea after"), fileName = legacy)
        assertThat(reader.readChat("one", null).messages.single().text).isEqualTo("tea after")
        val hit = reader.search("tea", null, 0).results.single()
        assertThat(reader.readChat(hit.sessionId, hit.cursor).messages.single().text).isEqualTo("tea after")
        assertThat(reader.listSessions(0).results).containsExactly("one")
    }

    @Test fun `opens the latest four visible passages chronologically and pages across message boundaries`() = runTest {
        val messages = (1..10).map { MessageRecord.User("m$it", it.toLong(), "Message $it") }
        save("chat", 1000, *messages.toTypedArray(), title = "Message 1")
        val latest = reader.readChat("chat", null)
        assertThat(latest.messages.map { it.text }).containsExactlyElementsIn((7..10).map { "Message $it" }).inOrder()
        assertThat(latest.newerCursor).isNull()
        val older = reader.readChat("chat", requireNotNull(latest.olderCursor))
        assertThat(older.messages.map { it.text }).containsExactlyElementsIn((3..6).map { "Message $it" }).inOrder()
        assertThat(reader.readChat("chat", requireNotNull(older.newerCursor))).isEqualTo(latest)
        val oldest = reader.readChat("chat", requireNotNull(older.olderCursor))
        assertThat(oldest.messages.map { it.text }).containsExactly("Message 1", "Message 2").inOrder()
        assertThat(oldest.olderCursor).isNull()
    }

    @Test fun `deep search and bidirectional reads preserve long escaped multilingual messages under the context limit`() = runTest {
        val noisy = "中🫖\"\\\u0000\n".repeat(350)
        val text = "${noisy}記得烏龍茶${noisy}"
        save("tea", 1000, MessageRecord.User("u", 2, "start"),
            MessageRecord.Agent("a", 3, listOf(ContentBlockRecord.FinalText(text)), true),
            MessageRecord.User("v", 4, "end"))
        val hit = reader.search("記得烏龍茶", null, 0).results.single()
        assertThat(hit.preview.length).isAtMost(50)
        assertThat(hit.preview).contains("記得烏龍茶")
        val middle = reader.readChat("tea", hit.cursor)
        assertThat(middle.messages.single().text).contains("記得烏龍茶")
        assertThat(middle.messages.single().continuesBefore).isTrue()
        assertThat(middle.messages.single().continuesAfter).isTrue()

        val pages = mutableListOf(middle)
        val seen = mutableSetOf<String>()
        var previous = middle.olderCursor
        while (previous != null) {
            check(seen.add(previous))
            val page = reader.readChat("tea", previous)
            pages.add(0, page)
            previous = page.olderCursor
        }
        var next = middle.newerCursor
        while (next != null) {
            check(seen.add(next))
            val page = reader.readChat("tea", next)
            pages.add(page)
            next = page.newerCursor
        }
        for (page in pages) {
            checkPageSize(page)
            assertThat(page.messages).isNotEmpty()
            for (passage in page.messages) {
                assertThat(passage.text.first().isLowSurrogate()).isFalse()
                assertThat(passage.text.last().isHighSurrogate()).isFalse()
            }
        }
        val transcript = pages.flatMap { it.messages }.joinToString("") { it.text }
        assertThat(transcript).isEqualTo("start${text}end")
    }

    @Test fun `discovery and full four passage reads keep their serialised output within budget`() = runTest {
        val ids = (1..8).map { "界".repeat(120) + it }
        val body = "match" + "\u0001".repeat(300)
        for ((index, id) in ids.withIndex()) {
            save(id, 1000L + index, MessageRecord.User("u", 1, body), fileName = "session-archived-$index.json")
        }
        val listed = mutableListOf<String>()
        val found = mutableListOf<String>()
        var at: Int? = 0
        while (at != null) {
            val page = reader.listSessions(at)
            assertThat(page.results).isNotEmpty()
            assertThat(Json.encodeToString(page).encodeToByteArray().size).isAtMost(1_600)
            listed.addAll(page.results)
            at = page.nextOffset
        }
        at = 0
        while (at != null) {
            val page = reader.search("match", null, at)
            assertThat(page.results).isNotEmpty()
            assertThat(Json.encodeToString(page).encodeToByteArray().size).isAtMost(1_600)
            found.addAll(page.results.map { it.sessionId })
            at = page.nextOffset
        }
        assertThat(listed).containsExactlyElementsIn(ids.reversed()).inOrder()
        assertThat(found).containsExactlyElementsIn(ids.reversed()).inOrder()
        val messages = (1..6).map { MessageRecord.User("$it", it.toLong(), "x".repeat(300)) }
        save("full", 2000, *messages.toTypedArray())
        val page = reader.readChat("full", null)
        assertThat(page.messages).hasSize(4)
        checkPageSize(page)
    }

    private fun checkPageSize(page: ChatReadPage) {
        val json = Json.encodeToString(page)
        assertThat(json.encodeToByteArray().size).isAtMost(1_800)
        val output = ResponseItem.FunctionCallOutput("read", "Success: $json")
        val history = HistoryManager()
        history.recordItems(listOf(output), TruncationPolicy.MINIMAL)
        assertThat(history.getAll().single()).isEqualTo(output)
    }

    @Test fun `rejects foreign and stale cursors and handles resumed deleted and empty chats`() = runTest {
        val file = save("one", 1000, MessageRecord.User("u", 1, "first"))
        save("two", 2000, MessageRecord.User("u", 2, "second"))
        save("empty", 3000)
        val hit = reader.search("first", "one", 0).results.single()
        suspend fun fails(id: String, cursor: String? = null) {
            assertThat(runCatching { reader.readChat(id, cursor) }.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        }
        fails("two", hit.cursor)
        fails("two", "bad cursor")
        assertThat(reader.readChat("empty", null).messages).isEmpty()
        fails("empty", hit.cursor)
        storage.writeSession(file, SessionRecord("one", 1000, 4000, listOf(MessageRecord.User("u", 1, "changed")))).getOrThrow()
        fails("one", hit.cursor)
        current = "one"
        fails("one")
        assertThat(reader.search("changed", "one", 0).results).isEmpty()
        current = null
        fails("two")
        assertThat(reader.listSessions(0).results).isEmpty()
        current = "two"
        storage.deleteSessionPair(file).getOrThrow()
        fails("one")
        fails("../two")
    }
}
