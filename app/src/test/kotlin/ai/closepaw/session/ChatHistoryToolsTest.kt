package ai.closepaw.session

import ai.closepaw.history.ChatHistoryReader
import ai.closepaw.history.model.MessageRecord
import ai.closepaw.history.model.SessionRecord
import ai.closepaw.history.storage.SessionStorage
import ai.closepaw.protocol.ApprovalMode
import ai.closepaw.test.FakeAndroidPlatform
import ai.closepaw.tool.AppClassifier
import ai.closepaw.tool.SimpleToolRouterContext
import ai.closepaw.tool.ToolCallResult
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
    private var enabled = true

    private fun tooling(excluded: Set<String> = emptySet(), history: ChatHistoryReader = reader) = SessionToolingBootstrapper.create(
        approvalMode = ApprovalMode.ALWAYS_ASK,
        appClassifier = AppClassifier(emptyMap()),
        chatHistory = history,
        chatHistoryEnabled = { enabled },
        excludedTools = excluded,
    )

    @Test fun `agent can discover a chat and look up what the user said`() = runTest {
        val record = SessionRecord("earlier", 1000, 2000, listOf(MessageRecord.User("m", 1000, "我喜歡烏龍茶")))
        storage.writeSession(storage.generateFileName(record.sessionId), record).getOrThrow()
        val tools = tooling()
        fun advertised() = tools.toolRegistry.generateResponsesApiTools().map { it.name() }
        assertThat(advertised()).containsAtLeast(list, search)
        val sessions = tools.toolRouter.execute(list, JSONObject(), context) as ToolCallResult.Success
        val id = JSONObject(sessions.output).getJSONArray("results").getJSONObject(0).getString("session_id")
        val params = JSONObject().put("query", "烏龍").put("session_id", id)
        val response = tools.toolRouter.execute(search, params, context) as ToolCallResult.Success
        val quote = JSONObject(response.output).getJSONArray("results").getJSONObject(0)
        assertThat(quote.getString("excerpt")).isEqualTo("我喜歡烏龍茶")
        assertThat(quote.getString("role")).isEqualTo("user")

        // The existing registry and delegated copies must observe a settings change between turns.
        val child = tools.toolRegistry.createFilteredCopy(setOf(list, search))
        enabled = false
        assertThat(advertised()).containsNoneOf(list, search)
        assertThat(child.generateResponsesApiTools()).isEmpty()
        assertThat(tools.toolRouter.execute(list, JSONObject(), context)).isInstanceOf(ToolCallResult.Error::class.java)
        assertThat(tools.toolRouter.execute(search, params, context)).isInstanceOf(ToolCallResult.Error::class.java)

        enabled = true
        assertThat(advertised()).containsAtLeast(list, search)
        assertThat(child.generateResponsesApiTools().map { it.name() }).containsExactly(list, search)
        assertThat(tools.toolRouter.execute(search, params, context)).isInstanceOf(ToolCallResult.Success::class.java)
        assertThat(tooling(setOf(search)).toolRegistry.get(search)).isNull()
    }

    @Test fun `validates queries and pagination before reading history`() {
        val registry = tooling().toolRegistry
        val searchTool = requireNotNull(registry.get(search))
        val listTool = requireNotNull(registry.get(list))
        for (invalid in listOf(
            JSONObject(), JSONObject().put("query", "  "), JSONObject().put("query", 7),
            JSONObject().put("session_id", JSONObject.NULL), JSONObject().put("query", "x".repeat(129)),
            JSONObject().put("query", "tea").put("offset", -1),
        )) {
            assertThat(searchTool.validate(invalid)).isInstanceOf(ValidationResult.Invalid::class.java)
        }
        for (offset in listOf("1", 1.5, Int.MAX_VALUE.toLong() + 1)) {
            assertThat(listTool.validate(JSONObject().put("offset", offset))).isInstanceOf(ValidationResult.Invalid::class.java)
        }
        assertThat(listTool.validate(JSONObject().put("query", "tea"))).isInstanceOf(ValidationResult.Invalid::class.java)
        assertThat(searchTool.validate(JSONObject().put("session_id", "earlier"))).isEqualTo(ValidationResult.Valid)
        assertThat(listTool.validate(JSONObject().put("offset", 8L))).isEqualTo(ValidationResult.Valid)
    }

    @Test fun `revoking access during a read withholds its results`() = runTest {
        val history = ChatHistoryReader(storage) {
            enabled = false
            "current"
        }
        val result = tooling(history = history).toolRouter.execute(list, JSONObject(), context)
        assertThat(result).isInstanceOf(ToolCallResult.Error::class.java)
        assertThat((result as ToolCallResult.Error).error).contains("turned off")
    }
}
