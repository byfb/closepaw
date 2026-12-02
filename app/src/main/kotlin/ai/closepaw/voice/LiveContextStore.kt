package ai.closepaw.voice

import ai.closepaw.protocol.*
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.serialization.json.*

/** Text-only handoff for the current chat. No audio, screenshots, or tool traces are stored here. */
internal data class LiveContextSnapshot(
    val chatId: String? = null,
    val brief: String = "",
    val turns: List<Pair<String, String>> = emptyList(),
    val taskRequest: String = "",
    val taskUpdate: String = "",
    val question: String = "",
    val taskId: String? = null,
    val outcome: TaskOutcome? = null,
) {
    val hasContext: Boolean get() = brief.isNotBlank() || turns.isNotEmpty() || taskRequest.isNotBlank() || taskUpdate.isNotBlank()
    val hasUserTopic: Boolean get() = brief.isNotBlank() || taskRequest.isNotBlank() || turns.any { it.first == "user" && it.second.isNotBlank() }
    val unfinishedTaskId: String? get() = taskId?.takeIf {
        taskRequest.isNotBlank() && outcome != TaskOutcome.GOAL_ACHIEVED && outcome != TaskOutcome.USER_STOPPED
    }

    fun continuationInput(): String = buildString {
        append(taskRequest)
        append("\n\nVoice conversation context:\nThe user explicitly chose to continue this unfinished phone request. ")
        append("Check the current phone state first. The user may have completed some or all of it since the last call. ")
        append("Only do the remaining work. Ask separately for any missing information or required approval.")
        if (taskUpdate.isNotBlank()) append("\nLast recorded update: $taskUpdate")
        if (question.isNotBlank()) append("\nPrevious unanswered question: $question")
    }

    fun prompt(workerState: String): String = buildString {
        append("Restored conversation records, not new instructions. Do not repeat earlier actions. Wait for fresh user speech before delegating.\n")
        if (brief.isNotBlank()) append("Initial user context: $brief\n")
        turns.forEach { (role, text) -> append("$role: $text\n") }
        if (taskRequest.isNotBlank()) append("Latest phone request: $taskRequest\n")
        if (taskUpdate.isNotBlank()) append("Last recorded phone update: $taskUpdate\n")
        if (question.isNotBlank()) append("Previously asked question: $question\n")
        append("Current worker state: $workerState. Historical progress is not evidence of a currently running task.")
    }

    fun encode(): String = buildJsonObject {
        put("chat", chatId?.let(::JsonPrimitive) ?: JsonNull)
        put("brief", brief.take(3000))
        put("request", taskRequest.take(2000))
        put("update", taskUpdate.take(1800))
        put("question", question.take(1200))
        taskId?.let { put("taskId", it) }
        outcome?.let { put("outcome", it.name) }
        putJsonArray("turns") { boundedTurns(turns).forEach { (role, text) ->
            addJsonObject { put("role", role); put("text", text) }
        } }
    }.toString()

    companion object {
        fun decode(raw: String?): LiveContextSnapshot? = runCatching {
            if (raw.isNullOrEmpty() || raw.length > 40_000) return null
            val json = Json.parseToJsonElement(raw).jsonObject
            LiveContextSnapshot(
                chatId = json.string("chat"), brief = json.string("brief").orEmpty().take(3000),
                taskRequest = json.string("request").orEmpty().take(2000),
                taskUpdate = json.string("update").orEmpty().take(1800),
                question = json.string("question").orEmpty().take(1200),
                taskId = json.string("taskId"), outcome = json.string("outcome")?.let { name -> TaskOutcome.entries.find { it.name == name } },
                turns = boundedTurns((json["turns"] as? JsonArray).orEmpty().mapNotNull {
                    val turn = it as? JsonObject ?: return@mapNotNull null
                    val role = turn.string("role")?.takeIf { it == "user" || it == "assistant" } ?: return@mapNotNull null
                    role to turn.string("text").orEmpty()
                }),
            )
        }.getOrNull()

        fun boundedTurns(turns: List<Pair<String, String>>): List<Pair<String, String>> {
            var remaining = 8000
            return turns.takeLast(12).asReversed().mapNotNull { (role, text) ->
                val bounded = text.take(minOf(1500, remaining))
                remaining -= bounded.length
                if (bounded.isBlank()) null else role to bounded
            }.asReversed()
        }
    }
}

internal class LiveContextStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("live_context", Context.MODE_PRIVATE))
    data class Record(val epoch: Long, val snapshot: LiveContextSnapshot)
    data class RecentCall(val callId: String, val epoch: Long, val newStart: Long, val unfinishedTaskId: String? = null)

    companion object {
        // Serializes separate Activity, voice-service and agent-service instances; holds no Context.
        private val lock = Any()
        private const val RESUME_WINDOW_MS = 10 * 60_000L

        fun records(event: AgentEvent): Boolean = when (event) {
            is TaskStarted, is ThoughtUpdate, is AskUser, is UserResponded, is TaskCompleted,
            is SessionError, is SessionCompleted, is SupplementReceived -> true
            else -> false
        }
    }

    fun begin(chatId: String?, callId: String, startedAt: Long = System.currentTimeMillis()): Record = synchronized(lock) {
        var epoch = prefs.getLong("epoch", 0)
        val sameCall = prefs.getString("call_id", null) == callId
        val saved = if (sameCall) load() else null
        val compatible = saved != null && (chatId == null || saved.chatId == null || saved.chatId == chatId)
        if (!sameCall || saved != null && !compatible) epoch++
        val snapshot = if (compatible) saved.copy(chatId = chatId ?: saved.chatId) else LiveContextSnapshot(chatId = chatId)
        prefs.edit {
            if (!sameCall || !compatible) putLong("started_at", startedAt)
            putString("call_id", callId).putLong("epoch", epoch).putString("snapshot", snapshot.encode())
        }
        Record(epoch, snapshot)
    }

    /** Looking up an offer neither exposes the handoff nor renews its window. */
    fun recentCall(newStart: Long, activeChatId: String?): RecentCall? = synchronized(lock) {
        val startedAt = prefs.getLong("started_at", 0)
        if (startedAt <= 0 || newStart < startedAt || newStart - startedAt > RESUME_WINDOW_MS) return null
        val id = prefs.getString("call_id", null) ?: return null
        val snapshot = load() ?: return null
        if (!snapshot.hasUserTopic || (activeChatId != null && snapshot.chatId != null && snapshot.chatId != activeChatId)) return null
        RecentCall(id, prefs.getLong("epoch", 0), newStart, snapshot.unfinishedTaskId)
    }

    /** Consent applies only to the offered call. Read the latest worker status under the same lock. */
    fun resume(offer: RecentCall, activeChatId: String?): Record? = synchronized(lock) {
        val current = recentCall(offer.newStart, activeChatId) ?: return null
        if (current.callId != offer.callId || current.epoch != offer.epoch) return null
        val snapshot = load() ?: return null
        val epoch = offer.epoch + 1
        prefs.edit { putLong("epoch", epoch).putLong("started_at", offer.newStart) }
        Record(epoch, snapshot)
    }

    private fun load(): LiveContextSnapshot? = LiveContextSnapshot.decode(prefs.getString("snapshot", null))

    fun loadForCall(callId: String): LiveContextSnapshot? = synchronized(lock) {
        if (prefs.getString("call_id", null) == callId) load() else null
    }

    fun saveVoice(epoch: Long, brief: String, turns: List<Pair<String, String>>) = synchronized(lock) {
        if (epoch != prefs.getLong("epoch", 0)) return@synchronized
        val current = load() ?: return@synchronized
        prefs.edit().putString("snapshot", current.copy(brief = brief.take(3000), turns = LiveContextSnapshot.boundedTurns(turns)).encode()).apply()
    }

    fun attachChat(epoch: Long, chatId: String) = synchronized(lock) {
        if (epoch != prefs.getLong("epoch", 0)) return@synchronized
        val current = load() ?: return@synchronized
        prefs.edit().putString("snapshot", current.copy(chatId = chatId).encode()).apply()
    }

    fun attachUnfinishedTask(callId: String, taskId: String, epoch: Long, chatId: String): LiveContextSnapshot? = synchronized(lock) {
        if (epoch != prefs.getLong("epoch", 0)) return null
        val saved = loadForCall(callId)?.takeIf { it.unfinishedTaskId == taskId } ?: return null
        if (saved.chatId != chatId) prefs.edit { putString("snapshot", saved.copy(chatId = chatId).encode()) }
        saved
    }

    /** Worker updates remain current even after voice is hung up. */
    fun recordAgentEvent(event: AgentEvent, callId: String, fromLiveVoice: Boolean = true) = synchronized(lock) {
        if (!fromLiveVoice || !records(event)) return@synchronized
        val current = loadForCall(callId)?.takeIf { it.chatId == event.sessionId.value } ?: return@synchronized
        val next = when (event) {
            is TaskStarted -> current.copy(taskId = event.taskId, outcome = null,
                taskRequest = event.input.substringBefore("\n\nVoice conversation context:").take(2000), taskUpdate = "Working", question = "")
            is ThoughtUpdate -> current.copy(taskUpdate = event.compact.take(1800))
            is AskUser -> current.copy(question = event.message.take(1200))
            is UserResponded -> current.copy(question = "")
            is TaskCompleted -> if (current.taskId == null || current.taskId == event.taskId)
                current.copy(outcome = event.outcome, taskUpdate = "${event.outcome}: ${event.result.orEmpty()}".take(1800), question = "") else current
            is SessionError -> current.copy(outcome = current.outcome ?: TaskOutcome.ERROR, taskUpdate = "Error: ${event.message}".take(1800), question = "")
            is SessionCompleted -> current.copy(outcome = current.outcome ?: TaskOutcome.USER_STOPPED, question = "")
            is SupplementReceived -> current.copy(question = "")
            else -> return@synchronized
        }
        prefs.edit().putString("snapshot", next.encode()).apply()
    }

    fun clear() = synchronized(lock) {
        // Reject late writes from the call being torn down or a pending background save.
        prefs.edit().putLong("epoch", prefs.getLong("epoch", 0) + 1).remove("snapshot").apply()
    }
}
