package ai.closepaw.ui.settings

import ai.closepaw.R
import ai.closepaw.llm.InstructionInterview
import ai.closepaw.llm.InterviewReply.Draft
import ai.closepaw.protocol.CustomInstructions
import ai.closepaw.ui.theme.PageMastheadDrillDown
import ai.closepaw.ui.theme.closePaw
import ai.closepaw.ui.theme.uiResources
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun CustomInstructionsSettingsPage(
    liveInstructions: String,
    coreInstructions: String,
    interviewer: InstructionInterview?,
    onSave: (String, String) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val strings = uiResources()
    var live by rememberSaveable(liveInstructions) { mutableStateOf(liveInstructions) }
    var core by rememberSaveable(coreInstructions) { mutableStateOf(coreInstructions) }
    var interviewing by remember { mutableStateOf(false) }
    var previous by remember(liveInstructions, coreInstructions) { mutableStateOf<Draft?>(null) }
    var localDraft by remember { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf<(() -> Unit)?>(null) }
    val changed = live != liveInstructions || core != coreInstructions
    val limit = CustomInstructions.MAX_LENGTH
    val valid = live.length <= limit && core.length <= limit
    fun leave(action: () -> Unit) { if (changed) confirmExit = action else action() }
    if (interviewing) {
        InstructionInterviewPage(
            interviewer = interviewer,
            onDraft = { draft, local ->
                val original = Draft(live, core)
                val updated = draft.appendTo(original)
                previous = original.takeIf { updated != original }
                localDraft = local
                live = updated.live
                core = updated.core
                interviewing = false
            },
            onCancel = { interviewing = false },
        )
        return
    }
    androidx.activity.compose.BackHandler { leave(onBack) }
    Column(Modifier.fillMaxWidth()) {
        PageMastheadDrillDown(strings.getString(R.string.ui_custom_instructions), onBack = { leave(onBack) }, onClose = { leave(onClose) })
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = MaterialTheme.closePaw.spacing.lg), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val original = previous
            if (original == null) {
                SettingsNavigationRow(
                    title = strings.getString(R.string.interview_start),
                    subtitle = strings.getString(R.string.interview_summary),
                    onClick = { interviewing = true },
                )
            } else {
                SettingsCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(strings.getString(if (localDraft) R.string.interview_review_local else R.string.interview_review),
                            modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { live = original.live; core = original.core; previous = null }) {
                            Text(strings.getString(R.string.interview_undo))
                        }
                    }
                }
            }
            OutlinedTextField(value = live, onValueChange = { if (it.length <= maxOf(limit, live.length)) live = it },
                isError = live.length > limit,
                label = { Text("GPT-Live") }, minLines = 4, maxLines = 10, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text(if (live.length > limit) strings.getString(R.string.interview_limit, limit)
                    else strings.getString(R.string.ui_speaking_style_and_conversation_context_applies_to_new_calls)) })
            OutlinedTextField(value = core, onValueChange = { if (it.length <= maxOf(limit, core.length)) core = it },
                isError = core.length > limit,
                label = { Text(strings.getString(R.string.ui_core_agent)) }, minLines = 4, maxLines = 10, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text(if (core.length > limit) strings.getString(R.string.interview_limit, limit)
                    else strings.getString(R.string.ui_phone_workflows_and_background_knowledge_applies_to_new_chats)) })
            Button(onClick = { onSave(live, core); previous = null }, enabled = changed && valid, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(strings.getString(R.string.ui_save))
            }
            Spacer(Modifier.height(16.dp))
        }
    }
    confirmExit?.let { exit ->
        AlertDialog(onDismissRequest = { confirmExit = null }, title = { Text(strings.getString(R.string.ui_save_changes)) },
            confirmButton = { TextButton(enabled = valid, onClick = { onSave(live, core); confirmExit = null; exit() }) { Text(strings.getString(R.string.ui_save)) } },
            dismissButton = { TextButton(onClick = { confirmExit = null; exit() }) { Text(strings.getString(R.string.ui_discard)) } })
    }
}
