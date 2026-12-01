package ai.closepaw.voice

import ai.closepaw.R
import ai.closepaw.protocol.ApprovalDecision
import ai.closepaw.session.spokenApproval
import kotlinx.serialization.json.JsonObject

/** A new call can hear the answer before it is allowed to read the previous conversation. */
internal class LiveResumeQuestion(val offer: LiveContextStore.RecentCall) {
    val prompt = if (offer.unfinishedTaskId != null) R.string.ui_resume_phone_question else R.string.ui_resume_voice_question
    enum class Choice { CONTINUE, START_NEW, NEW_REQUEST }
    data class Answer(val choice: Choice, val earlyDelegations: List<JsonObject> = emptyList())

    var announced = false
    var userSpeaking = false
        private set
    private var speechBeforeQuestion = false
    private val earlyDelegations = mutableListOf<JsonObject>()

    fun resetConnection() {
        announced = false
        userSpeaking = false
        speechBeforeQuestion = false
        earlyDelegations.clear()
    }

    fun receive(event: JsonObject): Answer? {
        when (event.string("type")) {
            "input_transcript.added" -> if (!event.obj("item")?.string("text").isNullOrBlank()) {
                userSpeaking = true
                if (!announced) speechBeforeQuestion = true
            }
            "delegation.created" -> if (userSpeaking && earlyDelegations.size < 16) earlyDelegations.add(event)
            "turn.done" -> {
                val turn = event.obj("turn") ?: return null
                if (turn.string("role") != "user") return null
                val text = turn.string("transcript").orEmpty().trim().trimEnd('.', '!', '?', '。', '！', '？', '，', ',').trim()
                val choice = when (text.lowercase()) {
                    "continue", "please continue", "yes, continue", "yes please continue", "yes, please continue",
                    "i want to continue", "continue where we left off", "resume", "carry on",
                    "繼續", "继续", "繼續啦", "繼續呀", "好啊", "係呀", "是的", "好，繼續", "好，继续", "接住做",
                    "想", "想呀", "我想繼續", "我想继续", "幫我繼續", "帮我继续", "繼續頭先嗰件事",
                    "繼續剛才的話題", "继续刚才的话题" -> Choice.CONTINUE
                    "start fresh", "new topic", "start over", "new conversation", "唔使", "唔繼續", "不繼續", "不继续",
                    "唔想", "不想", "唔使啦", "唔使喇", "唔洗", "不用", "不用了", "新話題", "新话题", "開始新對話", "开始新对话" -> Choice.START_NEW
                    else -> when (spokenApproval(text)) {
                        ApprovalDecision.APPROVED -> Choice.CONTINUE
                        ApprovalDecision.DENIED -> Choice.START_NEW
                        else -> Choice.NEW_REQUEST
                    }
                }
                val answer = when {
                    text.isEmpty() -> null
                    choice == Choice.NEW_REQUEST -> Answer(choice, earlyDelegations.toList())
                    announced && !speechBeforeQuestion -> Answer(choice)
                    else -> null
                }
                userSpeaking = false
                speechBeforeQuestion = false
                earlyDelegations.clear()
                return answer
            }
        }
        return null
    }
}
