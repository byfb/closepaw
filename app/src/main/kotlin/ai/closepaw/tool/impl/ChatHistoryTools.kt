package ai.closepaw.tool.impl

import ai.closepaw.history.ChatHistoryReader
import ai.closepaw.tool.ToolExecutionContext
import ai.closepaw.tool.ToolExecutionResult
import ai.closepaw.tool.ToolInvocation
import ai.closepaw.tool.ToolName
import ai.closepaw.tool.ToolSpec
import ai.closepaw.tool.ValidationResult
import ai.closepaw.tool.textToolSuccess
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

internal abstract class ChatHistoryTool(
    private val id: ToolName,
    private val enabled: () -> Boolean,
    private val requiredText: String? = null,
    optionalText: String? = null,
    paginated: Boolean = false,
) : ToolSpec {
    final override val name = id.raw
    final override val isAvailable get() = enabled()
    private val textKeys = listOfNotNull(requiredText, optionalText)
    final override val parameterSchema = JSONObject().apply {
        put("type", "object")
        put("additionalProperties", false)
        put("properties", JSONObject().apply {
            if (paginated) put("offset", JSONObject("""{"type":"integer","minimum":0,"maximum":2147483647}"""))
            for (key in textKeys) put(key, JSONObject("""{"type":"string","minLength":1,"maxLength":128}"""))
        })
        if (requiredText != null) put("required", JSONArray().put(requiredText))
    }

    override fun validate(params: JSONObject): ValidationResult {
        val properties = parameterSchema.getJSONObject("properties")
        if (params.keys().asSequence().any { !properties.has(it) }) {
            return ValidationResult.Invalid("Unknown parameter for $name")
        }
        if (params.has("offset")) {
            val offset = params.opt("offset")
            if ((offset !is Int && offset !is Long) || params.optLong("offset") !in 0L..Int.MAX_VALUE.toLong()) {
                return ValidationResult.Invalid("offset must be a nonnegative integer")
            }
        }
        for (key in textKeys) {
            if (key != requiredText && !params.has(key)) continue
            val value = params.opt(key)
            if (value !is String || value.isBlank() || value.length > 128) {
                return ValidationResult.Invalid("$key must be nonblank text of at most 128 characters")
            }
        }
        return ValidationResult.Valid
    }

    protected abstract suspend fun read(params: JSONObject): String

    final override fun createInvocation(params: JSONObject) = object : ToolInvocation {
        override val params = params
        override val toolName = name
        override fun getDescription() = id.displayName
        override suspend fun execute(context: ToolExecutionContext): ToolExecutionResult {
            val disabled = "Past chat access is turned off."
            if (!isAvailable) return ToolExecutionResult.Failure(disabled)
            val result = try {
                read(params)
            } catch (e: IllegalArgumentException) {
                return ToolExecutionResult.Failure(e.message ?: "Could not read past chat.")
            }
            // Access can be revoked while the files are being read.
            if (!isAvailable) return ToolExecutionResult.Failure(disabled)
            if (context.isCancelled()) return ToolExecutionResult.Cancelled()
            return textToolSuccess(result)
        }
    }
}

internal class ListChatSessionsTool(private val history: ChatHistoryReader, enabled: () -> Boolean) :
    ChatHistoryTool(ToolName.ListChatSessions, enabled, paginated = true) {
    override val description = "List up to 8 other saved ClosePaw session IDs, newest first. " +
        "Use next_offset as offset for another page. Use read_chat to open a specific chat."

    override suspend fun read(params: JSONObject) = Json.encodeToString(history.listSessions(params.optInt("offset")))
}

internal class SearchChatHistoryTool(private val history: ChatHistoryReader, enabled: () -> Boolean) :
    ChatHistoryTool(ToolName.SearchChatHistory, enabled, requiredText = "query", optionalText = "session_id", paginated = true) {
    override val description = "Find past chats by case-insensitive literal query. Optionally restrict to one session_id. " +
        "Returns up to 4 session IDs, each with one short preview and a cursor for read_chat at the match. " +
        "Use next_offset as offset for more matching sessions."

    override suspend fun read(params: JSONObject) = Json.encodeToString(history.search(
        query = params.getString("query").trim(),
        sessionId = if (params.has("session_id")) params.getString("session_id") else null,
        offset = params.optInt("offset"),
    ))
}

internal class ReadChatTool(private val history: ChatHistoryReader, enabled: () -> Boolean) :
    ChatHistoryTool(ToolName.ReadChat, enabled, requiredText = "session_id", optionalText = "cursor") {
    override val description = "Read a small chronological window of one saved chat. Supply the search cursor to read at " +
        "a match, or just session_id to read its latest messages. Returns speaker, time and text, up to 4 passages " +
        "and 1,200 bytes of quoted text. Long messages continue across pages. Use older_cursor or newer_cursor " +
        "as cursor only when the current window leaves the user's question unanswered."

    override suspend fun read(params: JSONObject) = Json.encodeToString(history.readChat(
        sessionId = params.getString("session_id"),
        cursor = if (params.has("cursor")) params.getString("cursor") else null,
    ))
}
