package ai.closepaw.voice

import ai.closepaw.R
import ai.closepaw.app.AgentService
import ai.closepaw.app.openAccessibilitySettings
import ai.closepaw.ui.settings.SettingsNavigationRow
import ai.closepaw.ui.theme.ClosePawTheme
import ai.closepaw.ui.theme.uiResources
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Both Android entries expose the same two controls. Android owns both settings. */
class GptLiveButtonSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ClosePawTheme {
                val strings = uiResources()
                AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text(strings.getString(R.string.ui_closepaw_accessibility)) },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            GptLiveAccessibilityOptions { openAccessibilitySettings(this@GptLiveButtonSettingsActivity) }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { finish() }) { Text(strings.getString(R.string.ui_done_action)) }
                    },
                )
            }
        }
    }
}

@Composable
internal fun GptLiveAccessibilityOptions(onServiceClick: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val strings = uiResources()
    val options by produceState<AccessibilityOptions?>(null, context, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            value = withContext(Dispatchers.IO) { context.readAccessibilityOptions() }
        }
    }
    val serviceName = strings.getString(R.string.app_name)
    val pawName = strings.getString(R.string.gpt_live_accessibility_name)
    val serviceStatus = options?.let { if (it.serviceEnabled) R.string.ui_enabled else R.string.ui_disabled }
    val pawStatus = options?.pawAssigned?.let { if (it) R.string.ui_paw_visible else R.string.ui_paw_hidden }
    fun label(name: Int, state: Int?) =
        listOfNotNull(strings.getString(name), state?.let { strings.getString(it) }).joinToString(" · ")

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsNavigationRow(
            title = serviceName,
            leadingIcon = {
                Icon(Icons.Outlined.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            },
            subtitle = label(R.string.ui_accessibility_master, serviceStatus),
            onClick = {
                onServiceClick()
                AgentService.instance?.openSettingsEntry(serviceName)
            },
        )
        SettingsNavigationRow(
            title = pawName,
            leadingIcon = {
                Icon(painterResource(R.drawable.ic_paw), contentDescription = null,
                    modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
            },
            subtitle = label(R.string.ui_gpt_live_floating_shortcut, pawStatus),
            onClick = {
                openAccessibilitySettings(context, GptLiveAccessibilityShortcutActivity::class.java)
                AgentService.instance?.openSettingsEntry(pawName)
            },
        )
        if (options?.serviceButtonAssigned == true) {
            Text(strings.getString(R.string.ui_service_shortcut_hint), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// After an explicit choice, open only the matching non-toggle row on Android's
// accessibility list. Never change a shortcut or grant permission on the user's behalf.
private fun AgentService.openSettingsEntry(label: String) {
    serviceScope.launch(Dispatchers.IO) {
        repeat(10) {
            delay(100)
            val root = rootInActiveWindow ?: return@repeat
            if (root.packageName == packageName) return@repeat
            if (root.packageName != "com.android.settings") return@launch
            val titles = root.findAccessibilityNodeInfosByViewId("android:id/title")
                .filter { it.isVisibleToUser }
            if (titles.none { it.text?.toString() == getString(R.string.app_name) } ||
                titles.none { it.text?.toString() == getString(R.string.gpt_live_accessibility_name) }
            ) return@repeat
            val title = titles.singleOrNull { it.text?.toString() == label } ?: return@launch
            val parent = title.parent ?: return@launch
            val row = if (parent.isClickable) parent else parent.parent ?: return@launch
            if (row.isVisibleToUser && row.isEnabled && row.isClickable && !row.isCheckable) {
                row.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            return@launch
        }
    }
}
