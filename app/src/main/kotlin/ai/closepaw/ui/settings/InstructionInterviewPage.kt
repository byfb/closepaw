package ai.closepaw.ui.settings

import ai.closepaw.R
import ai.closepaw.llm.InstructionInterview
import ai.closepaw.llm.InterviewReply.Draft
import ai.closepaw.llm.InterviewReply.Question
import ai.closepaw.llm.InterviewTurn
import ai.closepaw.ui.theme.PageMastheadDrillDown
import ai.closepaw.ui.theme.closePaw
import ai.closepaw.ui.theme.uiResources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private data class Answer(val question: Question, val text: String = "")

@Composable
internal fun InstructionInterviewPage(
    interviewer: InstructionInterview?,
    onDraft: (Draft, local: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    val strings = uiResources()
    val language = strings.configuration.locales[0].toLanguageTag()
    val questions = remember(strings, language) {
        fun question(title: Int, a: Int, b: Int) = Question(
            strings.getString(title), listOf(strings.getString(a), strings.getString(b))
        )
        listOf(
            question(R.string.interview_tone, R.string.interview_tone_brief, R.string.interview_tone_detail),
            question(R.string.interview_task, R.string.interview_task_schedule, R.string.interview_task_reply),
            question(R.string.interview_approval, R.string.interview_approval_send, R.string.interview_approval_change),
        )
    }
    // Keep the transcript in this composition only. Leaving cancels the request and discards it.
    val model = remember { interviewer }
    var answers by remember { mutableStateOf(listOf(Answer(questions.first()))) }
    var local by remember { mutableStateOf(model == null) }
    var loading by remember { mutableStateOf(false) }
    val current = answers.last()
    val final = answers.size == InstructionInterview.QUESTION_COUNT
    val focus = LocalFocusManager.current
    fun edit(text: String) {
        answers = answers.dropLast(1) + current.copy(text = text.take(InstructionInterview.ANSWER_LIMIT))
    }
    fun back() {
        focus.clearFocus()
        when {
            loading -> loading = false
            answers.size > 1 -> answers = answers.dropLast(1)
            else -> onCancel()
        }
    }
    BackHandler { back() }
    if (loading) {
        LaunchedEffect(Unit) {
            val turns = answers.map { InterviewTurn(it.question.question, it.text.trim()) }
            val reply = if (local) null else model?.next(turns, language)
            if (reply == null) local = true
            if (final) {
                val draft = reply as? Draft ?: Draft(
                    live = turns[0].answer,
                    core = strings.getString(R.string.interview_local_tasks, turns[1].answer, turns[2].answer),
                )
                onDraft(draft, local)
            } else {
                answers = answers + Answer(reply as? Question ?: questions[answers.size])
                loading = false
            }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        PageMastheadDrillDown(strings.getString(R.string.interview_title), onBack = ::back, onClose = onCancel)
        key(answers.size) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = MaterialTheme.closePaw.spacing.lg).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(painterResource(R.drawable.ic_paw), null, Modifier.size(19.dp), MaterialTheme.colorScheme.primary)
                    Text(
                        strings.getString(R.string.interview_count, answers.size, InstructionInterview.QUESTION_COUNT),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    current.question.question, style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                Column {
                    current.question.suggestions.forEach { suggestion ->
                        val selected = current.text == suggestion
                        Surface(
                            selected = selected, enabled = !loading,
                            onClick = { focus.clearFocus(); edit(suggestion) },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 48.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = selected, onClick = null, enabled = !loading)
                                Spacer(Modifier.width(12.dp))
                                Text(suggestion, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = current.text, onValueChange = ::edit,
                    readOnly = loading, label = { Text(strings.getString(R.string.interview_answer)) },
                    modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 5,
                    supportingText = if (current.text.length >= InstructionInterview.ANSWER_LIMIT) {
                        { Text("${current.text.length} / ${InstructionInterview.ANSWER_LIMIT}") }
                    } else null,
                )
                Text(
                    when {
                        model == null -> strings.getString(R.string.interview_local)
                        local -> strings.getString(R.string.interview_unavailable)
                        else -> strings.getString(R.string.interview_privacy, model.modelLabel)
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (loading) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(strings.getString(if (final) R.string.interview_drafting else R.string.interview_waiting),
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = { loading = false }) { Text(strings.getString(R.string.ui_cancel)) }
                    }
                } else {
                    Button(
                        onClick = { focus.clearFocus(); loading = true },
                        enabled = current.text.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(strings.getString(if (final) R.string.interview_draft else R.string.ui_continue))
                    }
                }
            }
        }
    }
}
