package ai.closepaw.voice

import ai.closepaw.R
import ai.closepaw.app.AgentService
import ai.closepaw.ui.theme.ClosePawTheme
import ai.closepaw.ui.theme.uiResources
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Android owns the shortcut assignments. Keep the system checkboxes as the only source of truth. */
class GptLiveButtonSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ClosePawTheme {
                val strings = uiResources()
                val canNavigate = AgentService.instance != null
                AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text(strings.getString(R.string.ui_gpt_live_floating_shortcut)) },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                            Text(strings.getString(R.string.ui_gpt_live_floating_instructions))
                            Text(strings.getString(R.string.ui_gpt_live_floating_keep_service))
                        }
                    },
                    dismissButton = {
                        if (canNavigate) TextButton(onClick = { finish() }) {
                            Text(strings.getString(R.string.ui_cancel))
                        }
                    },
                    confirmButton = {
                        if (canNavigate) TextButton(onClick = {
                            finish()
                            AgentService.instance?.openShortcutChoices()
                        }) { Text(strings.getString(R.string.ui_gpt_live_choose_shortcuts)) }
                        else TextButton(onClick = { finish() }) { Text(strings.getString(R.string.ui_done_action)) }
                    },
                )
            }
        }
    }
}

// Navigate only after the user's explicit request, and only from our own Android Settings page.
// Never click a switch, grant access, or change any shortcut. Other layouts use the manual hint.
private fun AgentService.openShortcutChoices() {
    serviceScope.launch(Dispatchers.IO) {
        // Wait for our dialog to leave the foreground. Stop if another app took focus.
        repeat(8) {
            delay(90)
            val root = rootInActiveWindow ?: return@repeat
            if (root.packageName == packageName) return@repeat
            if (root.packageName != "com.android.settings") return@launch
            val shortcut = root.closePawShortcutRow() ?: return@repeat
            shortcut.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            return@launch
        }
    }
}

private fun AccessibilityNodeInfo.closePawShortcutRow(): AccessibilityNodeInfo? {
    val toolbar = findAccessibilityNodeInfosByViewId("com.android.settings:id/collapsing_toolbar").singleOrNull()
    if (toolbar?.contentDescription?.toString() != "ClosePaw") return null
    val toggle = findAccessibilityNodeInfosByViewId("com.android.settings:id/switchWidget").singleOrNull()
        ?: return null
    if (!toggle.isCheckable || !toggle.isChecked || !toggle.isClickable) return null
    // Android can omit the non-interactive widget frame from the accessibility tree.
    val frame = toggle.parent ?: return null
    val row = if (frame.isClickable) frame else frame.parent ?: return null
    if (!row.isVisibleToUser || !row.isEnabled || !row.isClickable || row.isCheckable) return null
    val title = row.findAccessibilityNodeInfosByViewId("android:id/title").singleOrNull()
    return row.takeIf { title?.text?.contains("ClosePaw") == true }
}
