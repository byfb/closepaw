package ai.closepaw.voice

import ai.closepaw.R
import ai.closepaw.app.AgentService
import ai.closepaw.app.AuthStoreHolder
import ai.closepaw.app.MainActivity
import ai.closepaw.llm.LLMProvider
import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.RemoteViews
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** RemoteViews is sufficient for a single action and a short event-driven status. */
class GptLiveWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_REFRESH || intent.action == Intent.ACTION_LOCALE_CHANGED ||
            intent.action == "android.intent.action.APPLICATION_LOCALE_CHANGED") refresh(context)
        else super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)

    private fun refresh(context: Context) {
        val pending = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try { withTimeoutOrNull(8000) { runCatching { updateAll(context.applicationContext) } } }
            finally { pending.finish(); scope.cancel() }
        }
    }

    companion object {
        const val EXTRA_OPEN_SETTINGS = "open_gpt_live_settings"
        private const val ACTION_REFRESH = "ai.closepaw.voice.WIDGET_REFRESH"
        private val updateMutex = Mutex()

        fun requestUpdate(context: Context) {
            context.sendBroadcast(Intent(context, GptLiveWidget::class.java).setAction(ACTION_REFRESH))
        }

        fun settingsIntent(context: Context): Intent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_OPEN_SETTINGS, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        suspend fun updateAll(context: Context) = withContext(Dispatchers.IO) { updateMutex.withLock {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, GptLiveWidget::class.java))
            if (ids.isEmpty()) return@withContext
            val setupIssue = when {
                !runCatching { AuthStoreHolder.get(context).has(LLMProvider.OPENAI_CODEX) }.getOrDefault(false) ->
                    R.string.ui_not_signed_in
                AgentService.instance == null -> R.string.gpt_live_widget_accessibility_off
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                    R.string.gpt_live_widget_mic_off
                else -> null
            }
            manager.updateAppWidget(ids, views(context, LiveVoiceRuntime.state.value, setupIssue, LiveVoiceRuntime.task.value))
        } }

        internal fun views(
            context: Context, voice: LiveVoiceState, @StringRes setupIssue: Int?,
            task: LiveTaskStatus = LiveTaskStatus.NONE,
        ): RemoteViews {
            val strings = ai.closepaw.ui.theme.appResources(context)
            val status = when {
                !voice.running && setupIssue != null -> LiveStatus.SETUP
                voice.phase == LiveVoicePhase.Idle -> LiveStatus.READY
                voice.phase == LiveVoicePhase.Active && voice.muted && !voice.preview && !voice.audioInterrupted -> LiveStatus.MUTED
                else -> liveStatus(voice, task)
            }
            val statusText = strings.getString(if (status == LiveStatus.SETUP) requireNotNull(setupIssue) else status.label)
            val unmute = status == LiveStatus.MUTED && setupIssue == null
            val label = strings.getString(when {
                unmute -> R.string.gpt_live_widget_unmute
                voice.phase == LiveVoicePhase.Connecting -> R.string.ui_cancel
                voice.running -> if (voice.preview) R.string.ui_stop_preview else R.string.ui_end_voice
                setupIssue != null -> R.string.ui_set_up_voice
                status == LiveStatus.DISCONNECTED -> R.string.gpt_live_widget_reconnect
                else -> R.string.ui_start_voice
            })
            val action = when {
                unmute -> PendingIntent.getService(context, 7307,
                    Intent(context, GptLiveService::class.java).setAction(GptLiveService.ACTION_MUTE), PendingIntent.FLAG_IMMUTABLE)
                voice.running -> PendingIntent.getService(context, 7305,
                    Intent(context, GptLiveService::class.java).setAction(GptLiveService.ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
                setupIssue != null -> PendingIntent.getActivity(context, 7303, settingsIntent(context),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                else -> PendingIntent.getForegroundService(context, 7306,
                    Intent(context, GptLiveService::class.java).setAction(GptLiveService.ACTION_START), PendingIntent.FLAG_IMMUTABLE)
            }
            return RemoteViews(context.packageName, R.layout.gpt_live_widget).apply {
                val ink = context.getColor(status.ink)
                setColorStateList(android.R.id.background, "setBackgroundTintList", status.background)
                setInt(R.id.widget_mic, "setColorFilter", ink)
                setTextColor(R.id.widget_name, ink)
                setTextViewText(R.id.widget_status, statusText)
                setTextColor(R.id.widget_status, ink)
                setTextViewText(R.id.widget_action, label)
                setColorStateList(R.id.widget_action, "setBackgroundTintList", status.ink)
                setTextColor(R.id.widget_action, context.getColor(status.background))
                setContentDescription(R.id.widget_button, strings.getString(R.string.gpt_live_widget_accessibility, statusText, label))
                setOnClickPendingIntent(R.id.widget_button, action)
            }
        }
    }
}
