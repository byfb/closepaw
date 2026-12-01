package ai.closepaw.history

import ai.closepaw.history.model.ContentBlockRecord
import ai.closepaw.history.model.MessageRecord
import ai.closepaw.history.model.SessionRecord
import ai.closepaw.history.storage.SessionStorage
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class ChatHistoryPage<T>(
    val results: List<T>,
    @SerialName("next_offset") val nextOffset: Int? = null,
)

@Serializable
internal data class ChatSessionSummary(
    @SerialName("session_id") val sessionId: String,
    val title: String,
    @SerialName("updated_at") val updatedAt: String,
)

@Serializable
internal data class ChatHistoryMatch(
    @SerialName("session_id") val sessionId: String,
    val role: String,
    val timestamp: String,
    val excerpt: String,
)

/** Reads the same saved chats as the sidebar, one record at a time. */
internal class ChatHistoryReader(
    private val storage: SessionStorage,
    private val currentSessionId: () -> String?,
) {
    suspend fun listSessions(offset: Int): ChatHistoryPage<ChatSessionSummary> =
        previousSessions().map { record ->
            val title = record.summary?.takeIf { it.isNotBlank() }
                ?: record.messages.firstNotNullOfOrNull { (it as? MessageRecord.User)?.text }
            ChatSessionSummary(record.sessionId, excerpt(title.orEmpty(), 0, 80), isoTime(record.lastUpdated))
        }.page(offset)

    suspend fun search(query: String, sessionId: String?, offset: Int): ChatHistoryPage<ChatHistoryMatch> =
        previousSessions(sessionId).transform { record ->
            var matchedMessage = false
            suspend fun match(role: String, timestamp: Long, text: String) {
                val index = text.indexOf(query, ignoreCase = true)
                if (index >= 0 && text.isNotBlank()) {
                    matchedMessage = true
                    emit(ChatHistoryMatch(record.sessionId, role, isoTime(timestamp), excerpt(text, index, 240)))
                }
            }
            for (message in record.messages.asReversed()) {
                when (message) {
                    is MessageRecord.User -> match("user", message.timestamp, message.text)
                    is MessageRecord.Agent -> for (block in message.contentBlocks.asReversed()) {
                        when (block) {
                            is ContentBlockRecord.Text -> match("assistant", message.timestamp, block.text)
                            is ContentBlockRecord.FinalText -> match("assistant", message.timestamp, block.text)
                            is ContentBlockRecord.Thought, is ContentBlockRecord.Action -> Unit
                        }
                    }
                }
            }
            if (!matchedMessage && query.isNotEmpty()) {
                record.summary?.let { match("summary", record.lastUpdated, it) }
            }
        }.page(offset)

    private fun previousSessions(sessionId: String? = null): Flow<SessionRecord> = flow {
        // The recorder owns the persisted ID for both new and resumed chats.
        val current = currentSessionId() ?: return@flow
        if (sessionId == current) return@flow
        for (file in storage.listSessionFiles()) {
            val record = storage.readSession(file.name).getOrNull() ?: continue
            if (record.sessionId != current && (sessionId == null || record.sessionId == sessionId)) {
                emit(record)
            }
        }
    }

    private suspend fun <T> Flow<T>.page(offset: Int): ChatHistoryPage<T> = withContext(Dispatchers.IO) {
        val rows = drop(offset).take(PAGE_SIZE + 1).toList()
        ChatHistoryPage(rows.take(PAGE_SIZE), if (rows.size > PAGE_SIZE) offset + PAGE_SIZE else null)
    }

    private fun isoTime(millis: Long) = Instant.ofEpochMilli(millis).toString()

    private fun excerpt(text: String, index: Int, length: Int): String {
        var start = (index - length / 4).coerceIn(0, (text.length - length).coerceAtLeast(0))
        var end = minOf(start + length, text.length)
        if (start > 0 && text[start].isLowSurrogate()) start--
        if (end < text.length && text[end].isLowSurrogate()) end++
        return buildString {
            if (start > 0) append('…')
            append(text, start, end)
            if (end < text.length) append('…')
        }
    }

    private companion object {
        const val PAGE_SIZE = 8
    }
}
