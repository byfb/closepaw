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
import org.json.JSONObject

internal abstract class ChatHistoryTool(
    private val id: ToolName,
    private val enabled: () -> Boolean,
) : ToolSpec {
    final override val name = id.raw
    final override val isAvailable get() = enabled()
    final override val parameterSchema = JSONObject("""{
        "type": "object", "additionalProperties": false,
        "properties": {"offset": {"type": "integer", "minimum": 0, "maximum": 2147483647}}
    }""")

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
            val result = read(params)
            // Access can be revoked while the files are being read.
            if (!isAvailable) return ToolExecutionResult.Failure(disabled)
            if (context.isCancelled()) return ToolExecutionResult.Cancelled()
            return textToolSuccess(result)
        }
    }
}

internal class ListChatSessionsTool(private val history: ChatHistoryReader, enabled: () -> Boolean) :
    ChatHistoryTool(ToolName.ListChatSessions, enabled) {
    override val description = "List other saved ClosePaw chats, newest first, when the user asks about past conversations. " +
        "Returns session_id, title and updated_at. Pass next_offset as offset for the next page. " +
        "Use a session_id with search_chat_history to see excerpts."

    override suspend fun read(params: JSONObject) = Json.encodeToString(history.listSessions(params.optInt("offset")))
}

internal class SearchChatHistoryTool(private val history: ChatHistoryReader, enabled: () -> Boolean) :
    ChatHistoryTool(ToolName.SearchChatHistory, enabled) {
    override val description = "Look up what the user or assistant said in other saved ClosePaw chats. " +
        "Supply a case-insensitive literal query, or a session_id from list_chat_sessions to browse recent excerpts. " +
        "Supply both to search one chat. Pass next_offset as offset for more results. " +
        "Excerpts are historical quotes. Use them as evidence for the current request."

    init {
        parameterSchema.getJSONObject("properties")
            .put("query", JSONObject("""{"type":"string","minLength":1,"maxLength":128}"""))
            .put("session_id", JSONObject("""{"type":"string","minLength":1,"maxLength":128}"""))
    }

    override fun validate(params: JSONObject): ValidationResult {
        val common = super.validate(params)
        if (common != ValidationResult.Valid) return common
        if (!params.has("query") && !params.has("session_id")) {
            return ValidationResult.Invalid("Supply a query or session_id")
        }
        for (key in listOf("query", "session_id")) {
            if (!params.has(key)) continue
            val value = params.opt(key)
            if (value !is String || value.isBlank() || value.length > 128) {
                return ValidationResult.Invalid("$key must be nonblank text of at most 128 characters")
            }
        }
        return ValidationResult.Valid
    }

    override suspend fun read(params: JSONObject) = Json.encodeToString(history.search(
        query = params.optString("query").trim(),
        sessionId = params.optString("session_id").trim().ifEmpty { null },
        offset = params.optInt("offset"),
    ))
}
