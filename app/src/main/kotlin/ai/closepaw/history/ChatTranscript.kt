package ai.closepaw.history

import ai.closepaw.history.model.ContentBlockRecord
import ai.closepaw.history.model.MessageRecord
import ai.closepaw.history.model.SessionRecord
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class ChatReadPage(
    val messages: List<ChatPassage>,
    @SerialName("older_cursor") val olderCursor: String? = null,
    @SerialName("newer_cursor") val newerCursor: String? = null,
)

@Serializable
internal data class ChatPassage(
    val role: String,
    val timestamp: String,
    val text: String,
    @SerialName("continues_before") val continuesBefore: Boolean = false,
    @SerialName("continues_after") val continuesAfter: Boolean = false,
)

/** Projects saved messages onto the text the user could see. Cursors point between code points. */
internal class ChatTranscript(private val record: SessionRecord) {
    private data class Passage(val role: String, val time: Long, val text: String) {
        fun excerpt(start: Int, end: Int) = ChatPassage(
            role = role,
            timestamp = Instant.ofEpochMilli(time).toString(),
            text = text.substring(start, end),
            continuesBefore = start > 0,
            continuesAfter = end < text.length,
        )
    }

    private val passages = buildList {
        val firstUser = record.messages.firstNotNullOfOrNull { (it as? MessageRecord.User)?.text }
        val summary = record.summary
        if (!summary.isNullOrBlank() && summary != firstUser &&
            !(summary.endsWith("...") && firstUser?.startsWith(summary.dropLast(3)) == true)
        ) {
            add(Passage("summary", record.lastUpdated, summary))
        }
        for (message in record.messages) {
            when (message) {
                is MessageRecord.User -> if (message.text.isNotBlank()) {
                    add(Passage("user", message.timestamp, message.text))
                }
                is MessageRecord.Agent -> for (block in message.contentBlocks) {
                    val text = when (block) {
                        is ContentBlockRecord.Text -> block.text
                        is ContentBlockRecord.FinalText -> block.text
                        is ContentBlockRecord.Thought, is ContentBlockRecord.Action -> continue
                    }
                    if (text.isNotBlank()) add(Passage("assistant", message.timestamp, text))
                }
            }
        }
    }

    private val revision by lazy {
        UUID.nameUUIDFromBytes("${record.sessionId}/${record.lastUpdated}".encodeToByteArray()).toString()
    }

    fun find(query: String): ChatHistoryMatch? {
        for (index in passages.indices.reversed()) {
            val text = passages[index].text
            val hit = text.indexOf(query, ignoreCase = true)
            if (hit < 0) continue
            val start = text.codePointStart((hit - 12).coerceAtLeast(0))
            val end = text.codePointStart(start + minOf(PREVIEW_LENGTH, text.length - start))
            val preview = buildString {
                if (start > 0) append('…')
                append(text, start, end)
                if (end < text.length) append('…')
            }
            return ChatHistoryMatch(record.sessionId, preview, cursor(readStart(index, hit), forward = true))
        }
        return null
    }

    private fun readStart(index: Int, hit: Int): Position {
        val passage = passages[index]
        val start = passage.text.codePointStart((hit - READ_LEAD_LENGTH).coerceAtLeast(0))
        // Include the preceding question when both it and the lead-in fit before the match.
        if (start == 0 && passage.role == "assistant") {
            val prior = passages.getOrNull(index - 1)
            if (prior?.role == "user" && prior.text.length <= READ_LEAD_LENGTH - hit) return Position(index - 1, 0)
        }
        return Position(index, start)
    }

    fun read(token: String?): ChatReadPage {
        if (passages.isEmpty() && token == null) return ChatReadPage(emptyList())
        val (position, forward) = if (token == null) {
            Position(passages.lastIndex, passages.last().text.length) to false
        } else {
            parseCursor(token)
        }

        val result = ArrayList<ChatPassage>(MAX_PASSAGES)
        var remaining = TEXT_BYTE_BUDGET
        var boundary = position
        while (result.size < MAX_PASSAGES && remaining > 0) {
            val next = adjacent(boundary, forward) ?: break
            val passage = passages[next.index]
            val text = passage.text
            var offset = next.offset
            // Charge the escaped UTF-8 cost. Always include or defer a complete code point.
            while (if (forward) offset < text.length else offset > 0) {
                val cp = if (forward) text.codePointAt(offset) else text.codePointBefore(offset)
                val cost = escapedBytes(cp)
                if (cost > remaining) break
                remaining -= cost
                val width = Character.charCount(cp)
                offset += if (forward) width else -width
            }
            if (offset == next.offset) break
            result += passage.excerpt(minOf(offset, next.offset), maxOf(offset, next.offset))
            boundary = Position(next.index, offset)
            if (offset > 0 && offset < text.length) break
        }
        if (!forward) result.reverse()
        val start = if (forward) position else boundary
        val end = if (forward) boundary else position
        return ChatReadPage(
            messages = result,
            olderCursor = adjacent(start, forward = false)?.let { cursor(it, forward = false) },
            newerCursor = adjacent(end, forward = true)?.let { cursor(it, forward = true) },
        )
    }

    private data class Position(val index: Int, val offset: Int)

    /** Normalize a passage boundary onto the side that still contains text. */
    private fun adjacent(point: Position, forward: Boolean): Position? {
        if (forward && point.offset == passages[point.index].text.length) {
            return if (point.index < passages.lastIndex) Position(point.index + 1, 0) else null
        }
        if (!forward && point.offset == 0) {
            return if (point.index > 0) Position(point.index - 1, passages[point.index - 1].text.length) else null
        }
        return point
    }

    private fun cursor(point: Position, forward: Boolean): String {
        val direction = if (forward) "f" else "b"
        return "$revision/$direction/${point.index}/${point.offset}"
    }

    private fun parseCursor(token: String): Pair<Position, Boolean> {
        val parts = token.split('/')
        val index = parts.getOrNull(2)?.toIntOrNull()
        val offset = parts.getOrNull(3)?.toIntOrNull()
        require(parts.size == 4 && parts[0] == revision && parts[1] in setOf("f", "b") &&
            index != null && index in passages.indices && offset != null &&
            offset in 0..passages[index].text.length && passages[index].text.codePointStart(offset) == offset
        ) { "Invalid or outdated cursor. Search again or open this chat without a cursor." }
        return Position(index, offset) to (parts[1] == "f")
    }

    private fun String.codePointStart(index: Int): Int =
        if (index > 0 && index < length && Character.isSurrogatePair(this[index - 1], this[index])) index - 1 else index

    private fun escapedBytes(codePoint: Int): Int = when {
        codePoint < 0x20 -> 6 // A JSON control escape can take six ASCII bytes.
        codePoint == '"'.code || codePoint == '\\'.code -> 2
        codePoint <= 0x7f -> 1
        codePoint <= 0x7ff -> 2
        codePoint in 0xd800..0xdfff -> 6 // Unpaired surrogate.
        codePoint <= 0xffff -> 3
        else -> 4
    }

    private companion object {
        const val PREVIEW_LENGTH = 48
        const val READ_LEAD_LENGTH = 64
        const val MAX_PASSAGES = 4
        const val TEXT_BYTE_BUDGET = 1_200
    }
}
