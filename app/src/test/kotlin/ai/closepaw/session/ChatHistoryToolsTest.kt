package ai.closepaw.session

import ai.closepaw.history.ChatHistoryReader
import ai.closepaw.history.model.ContentBlockRecord
import ai.closepaw.history.model.MessageRecord
import ai.closepaw.history.model.SessionRecord
import ai.closepaw.history.storage.SessionStorage
import ai.closepaw.protocol.ApprovalMode
import ai.closepaw.test.FakeAndroidPlatform
import ai.closepaw.tool.AppClassifier
import ai.closepaw.tool.SimpleToolRouterContext
import ai.closepaw.tool.ToolCallResult
import ai.closepaw.tool.ToolExecutionResult
import ai.closepaw.tool.ToolName
import ai.closepaw.tool.ValidationResult
import android.content.Context
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatHistoryToolsTest {
    @get:Rule val folder = TemporaryFolder()
    private val storage by lazy {
        val context = mockk<Context>()
        every { context.filesDir } returns folder.root
        SessionStorage(context)
    }
    private val reader by lazy { ChatHistoryReader(storage) { "current" } }
    private val context = SimpleToolRouterContext(FakeAndroidPlatform())
    private val list = ToolName.ListChatSessions.raw
    private val search = ToolName.SearchChatHistory.raw
    private val read = ToolName.ReadChat.raw
    private var enabled = true

    private fun tooling(excluded: Set<String> = emptySet(), history: ChatHistoryReader = reader) = SessionToolingBootstrapper.create(
        approvalMode = ApprovalMode.ALWAYS_ASK,
        appClassifier = AppClassifier(emptyMap()),
        chatHistory = history,
        chatHistoryEnabled = { enabled },
        excludedTools = excluded,
    )

    private suspend fun saveChat() {
        val record = SessionRecord("earlier", 1000, 2000, listOf(
            MessageRecord.User("m", 1000, "上次點哪款茶？"),
            MessageRecord.Agent("a", 1010, listOf(ContentBlockRecord.FinalText("你點的是烏龍茶。")), true),
        ))
        storage.writeSession(storage.generateFileName(record.sessionId), record).getOrThrow()
    }

    @Test fun `agent can discover just IDs then open the search hit to get its speaker and context`() = runTest {
        saveChat()
        val tools = tooling()
        assertThat(tools.toolRegistry.generateResponsesApiTools().map { it.name() }).containsAtLeast(list, search, read)
        suspend fun call(name: String, params: JSONObject) =
            JSONObject((tools.toolRouter.execute(name, params, context) as ToolCallResult.Success).output)

        val ids = call(list, JSONObject()).getJSONArray("results")
        assertThat(ids.get(0)).isEqualTo("earlier")
        val session = JSONObject().put("session_id", ids.getString(0))
        val result = call(search, JSONObject(session.toString()).put("query", "烏龍")).getJSONArray("results").getJSONObject(0)
        assertThat(result.keys().asSequence().toList()).containsExactly("session_id", "preview", "cursor")
        assertThat(result.getString("preview")).contains("烏龍")
        val messages = call(read, session.put("cursor", result.getString("cursor"))).getJSONArray("messages")
        assertThat(messages.getJSONObject(0).getString("role")).isEqualTo("user")
        assertThat(messages.getJSONObject(1).getString("role")).isEqualTo("assistant")
        assertThat(messages.getJSONObject(1).getString("text")).isEqualTo("你點的是烏龍茶。")
        assertThat(tools.toolRouter.execute(read, session.put("cursor", "wrong"), context)).isInstanceOf(ToolCallResult.Error::class.java)
        assertThat(tools.toolRouter.execute(read, JSONObject().put("session_id", "current"), context)).isInstanceOf(ToolCallResult.Error::class.java)
    }

    @Test fun `one setting hides and blocks all history tools including cached invocations and delegated copies`() = runTest {
        saveChat()
        val tools = tooling()
        val calls = mapOf(list to JSONObject(), search to JSONObject().put("query", "茶"), read to JSONObject().put("session_id", "earlier"))
        val child = tools.toolRegistry.createFilteredCopy(calls.keys)
        val invocations = calls.map { (name, params) -> requireNotNull(tools.toolRegistry.get(name)).createInvocation(params) }
        enabled = false
        assertThat(tools.toolRegistry.generateResponsesApiTools().map { it.name() }).containsNoneOf(list, search, read)
        assertThat(child.generateResponsesApiTools()).isEmpty()
        for ((name, params) in calls) {
            assertThat(tools.toolRouter.execute(name, params, context)).isInstanceOf(ToolCallResult.Error::class.java)
        }
        for (invocation in invocations) {
            assertThat(invocation.execute(mockk(relaxed = true))).isInstanceOf(ToolExecutionResult.Failure::class.java)
        }
        enabled = true
        assertThat(child.generateResponsesApiTools().map { it.name() }).containsExactly(list, search, read)
        for ((name, params) in calls) {
            assertThat(tools.toolRouter.execute(name, params, context)).isInstanceOf(ToolCallResult.Success::class.java)
            assertThat(tooling(calls.keys).toolRegistry.get(name)).isNull()
        }
    }

    @Test fun `requires query for search and session ID for read and rejects overrides to page sizes`() {
        val registry = tooling().toolRegistry
        val searchTool = requireNotNull(registry.get(search))
        val listTool = requireNotNull(registry.get(list))
        val readTool = requireNotNull(registry.get(read))
        assertThat(searchTool.parameterSchema.getJSONArray("required").getString(0)).isEqualTo("query")
        assertThat(readTool.parameterSchema.getJSONArray("required").getString(0)).isEqualTo("session_id")
        for (invalid in listOf(
            JSONObject(), JSONObject().put("query", "  "), JSONObject().put("query", 7),
            JSONObject().put("session_id", "earlier"), JSONObject().put("query", "x".repeat(129)),
            JSONObject().put("query", "tea").put("session_id", JSONObject.NULL),
            JSONObject().put("query", "tea").put("offset", -1),
        )) {
            assertThat(searchTool.validate(invalid)).isInstanceOf(ValidationResult.Invalid::class.java)
        }
        for (offset in listOf("1", 1.5, Int.MAX_VALUE.toLong() + 1)) {
            assertThat(listTool.validate(JSONObject().put("offset", offset))).isInstanceOf(ValidationResult.Invalid::class.java)
        }
        val session = JSONObject().put("session_id", "earlier")
        assertThat(readTool.validate(session)).isEqualTo(ValidationResult.Valid)
        for (invalid in listOf(
            JSONObject(), JSONObject().put("session_id", " "), JSONObject().put("cursor", "only"),
            JSONObject(session.toString()).put("cursor", "x".repeat(129)), JSONObject(session.toString()).put("cursor", 42),
            JSONObject(session.toString()).put("limit", 1000), JSONObject(session.toString()).put("offset", 1),
        )) {
            assertThat(readTool.validate(invalid)).isInstanceOf(ValidationResult.Invalid::class.java)
        }
        assertThat(listTool.validate(JSONObject().put("query", "tea"))).isInstanceOf(ValidationResult.Invalid::class.java)
        assertThat(listTool.validate(JSONObject().put("offset", 8L))).isEqualTo(ValidationResult.Valid)
    }

    @Test fun `revoking access during lookup withholds results for all three tools`() = runTest {
        saveChat()
        val history = ChatHistoryReader(storage) {
            enabled = false
            "current"
        }
        val tools = tooling(history = history)
        val calls = mapOf(list to JSONObject(), search to JSONObject().put("query", "茶"), read to JSONObject().put("session_id", "earlier"))
        for ((name, params) in calls) {
            enabled = true
            val result = tools.toolRouter.execute(name, params, context) as ToolCallResult.Error
            assertThat(result.error).contains("turned off")
        }
    }
}
