package ai.closepaw.voice

import ai.closepaw.app.AgentService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings

internal data class AccessibilityOptions(
    val serviceEnabled: Boolean,
    val pawAssigned: Boolean?,
    val serviceButtonAssigned: Boolean,
)

private fun String?.includes(target: ComponentName) =
    this?.splitToSequence(':')?.any { ComponentName.unflattenFromString(it) == target } == true

internal fun Context.isAutomationEnabled(): Boolean = try {
    Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        .includes(ComponentName(this, AgentService::class.java))
} catch (_: SecurityException) {
    AgentService.instance != null
}

// Android stores the hardware shortcut separately. Only the button assignment can show the paw.
internal fun Context.readAccessibilityOptions(): AccessibilityOptions {
    val enabled = isAutomationEnabled()
    return try {
        accessibilityOptions(
            enabled,
            Settings.Secure.getString(contentResolver, "accessibility_button_targets"),
        )
    } catch (_: SecurityException) {
        // Some vendors restrict shortcut reads. Keep both navigation actions available.
        AccessibilityOptions(enabled, null, false)
    }
}

internal fun Context.accessibilityOptions(
    serviceEnabled: Boolean,
    buttonTargets: String?,
): AccessibilityOptions = AccessibilityOptions(
    serviceEnabled = serviceEnabled,
    pawAssigned = buttonTargets.includes(ComponentName(this, GptLiveAccessibilityShortcutActivity::class.java)),
    serviceButtonAssigned = buttonTargets.includes(ComponentName(this, AgentService::class.java)),
)
