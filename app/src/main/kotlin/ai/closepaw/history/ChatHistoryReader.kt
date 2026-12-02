package ai.closepaw.history

import ai.closepaw.history.model.SessionRecord
import ai.closepaw.history.storage.SessionStorage
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class ChatHistoryPage<T>(
    val results: List<T>,
    @SerialName("next_offset") val nextOffset: Int? = null,
)

@Serializable
internal data class ChatHistoryMatch(
    @SerialName("session_id") val sessionId: String,
    val preview: String,
    val cursor: String,
)

/** Reads the same saved chats as the sidebar, one record at a time. */
internal class ChatHistoryReader(
    private val storage: SessionStorage,
    private val currentSessionId: () -> String?,
) {
    private data class FileIdentity(val modified: Long, val size: Long, val sessionId: String)
    private val identities = ConcurrentHashMap<String, FileIdentity>()

    suspend fun listSessions(offset: Int): ChatHistoryPage<String> =
        previousSessions().map { it.sessionId }.page(offset, limit = 8)

    suspend fun search(query: String, sessionId: String?, offset: Int): ChatHistoryPage<ChatHistoryMatch> {
        require(query.isNotBlank()) { "Supply a search query." }
        return previousSessions(sessionId).mapNotNull { ChatTranscript(it).find(query) }.page(offset, limit = 4)
    }

    suspend fun readChat(sessionId: String, cursor: String?): ChatReadPage = withContext(Dispatchers.IO) {
        val record = requireNotNull(previousSessions(sessionId).firstOrNull()) { "Saved chat unavailable." }
        ChatTranscript(record).read(cursor)
    }

    private fun previousSessions(sessionId: String? = null): Flow<SessionRecord> = flow {
        val current = currentSessionId() ?: return@flow
        if (sessionId == current) return@flow
        val seen = mutableSetOf<String>()
        for (file in storage.listSessionFiles()) {
            // After discovery, a scoped read can skip unrelated transcripts, including legacy filenames.
            val modified = file.lastModified()
            val size = file.length()
            val known = identities[file.name]
            if (sessionId != null && known != null && known.modified == modified &&
                known.size == size && known.sessionId != sessionId
            ) continue
            val record = storage.readSession(file.name).getOrNull() ?: continue
            val id = record.sessionId
            identities[file.name] = FileIdentity(modified, size, id)
            if (id == current || id.isBlank() || id.length > 128 || (sessionId != null && id != sessionId)) continue
            if (seen.add(id)) emit(record)
            if (sessionId != null) return@flow
        }
    }

    private suspend inline fun <reified T> Flow<T>.page(offset: Int, limit: Int): ChatHistoryPage<T> =
        withContext(Dispatchers.IO) {
            val rows = drop(offset).take(limit + 1).toList()
            // Count serialized rows so quotes, control characters and multi-byte text fit the same budget.
            var remainingBytes = 1_500
            val page = rows.take(limit).takeWhile { row ->
                remainingBytes -= Json.encodeToString(row).encodeToByteArray().size + 1
                remainingBytes >= 0
            }
            ChatHistoryPage(page, if (page.size < rows.size) offset + page.size else null)
        }
}
