package ai.closepaw.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import ai.closepaw.llm.LFMLLMClient
import ai.closepaw.ui.settings.ModelLoadingStatus
import ai.closepaw.ui.viewer.VirtualDisplayViewerActivity

internal fun LFMLLMClient.ModelLoadingState.toUiStatus(): ModelLoadingStatus {
    return when (this) {
        is LFMLLMClient.ModelLoadingState.NotLoaded -> ModelLoadingStatus.Idle
        is LFMLLMClient.ModelLoadingState.Downloading -> ModelLoadingStatus.Downloading(progress)
        is LFMLLMClient.ModelLoadingState.Loading -> ModelLoadingStatus.Loading
        is LFMLLMClient.ModelLoadingState.Ready -> ModelLoadingStatus.Ready
        is LFMLLMClient.ModelLoadingState.Error -> ModelLoadingStatus.Error(message)
    }
}

internal fun accessibilitySettingsIntent(context: Context, target: Class<*>): Intent =
    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
        // Android Settings highlights the requested row. Other implementations may ignore the hint.
        putExtra(":settings:fragment_args_key", ComponentName(context, target).flattenToString())
    }

internal fun openAccessibilitySettings(context: Context, target: Class<*> = AgentService::class.java) {
    context.startActivity(accessibilitySettingsIntent(context, target))
}

internal fun openOverlaySettings(context: Context) {
    val intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
    context.startActivity(intent)
}

internal fun openViewer(context: Context) {
    context.startActivity(Intent(context, VirtualDisplayViewerActivity::class.java))
}
