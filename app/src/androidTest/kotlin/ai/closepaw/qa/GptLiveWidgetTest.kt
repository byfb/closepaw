package ai.closepaw.qa

import ai.closepaw.R
import ai.closepaw.voice.GptLiveWidget
import ai.closepaw.voice.LiveTaskStatus
import ai.closepaw.voice.LiveVoicePhase
import ai.closepaw.voice.LiveVoiceState
import android.appwidget.AppWidgetHostView
import android.content.res.Configuration
import android.view.View.MeasureSpec
import android.widget.Button
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GptLiveWidgetTest {
    @Test fun stateAndActionStayReadableAndShareOneFullSizeButton() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val idle = LiveVoiceState()
        val active = LiveVoiceState(phase = LiveVoicePhase.Active)
        data class Case(val voice: LiveVoiceState, val status: Int, val action: Int,
                        val issue: Int? = null, val task: LiveTaskStatus = LiveTaskStatus.NONE)
        val cases = listOf(
            Case(idle, R.string.ui_ready, R.string.ui_start_voice),
            Case(idle, R.string.ui_not_signed_in, R.string.ui_set_up_voice, R.string.ui_not_signed_in),
            Case(idle, R.string.gpt_live_widget_accessibility_off, R.string.ui_set_up_voice, R.string.gpt_live_widget_accessibility_off),
            Case(idle, R.string.gpt_live_widget_mic_off, R.string.ui_set_up_voice, R.string.gpt_live_widget_mic_off),
            Case(active, R.string.ui_voice_listening, R.string.ui_end_voice),
            Case(active.copy(speaking = true), R.string.ui_replying, R.string.ui_end_voice),
            Case(active.copy(phase = LiveVoicePhase.Connecting), R.string.ui_connecting, R.string.ui_cancel),
            Case(active.copy(muted = true, speaking = true), R.string.ui_microphone_muted, R.string.gpt_live_widget_unmute),
            Case(active.copy(audioInterrupted = true), R.string.ui_audio_interrupted, R.string.ui_end_voice),
            Case(active.copy(preview = true), R.string.ui_previewing, R.string.ui_stop_preview),
            Case(active.copy(hasPhoneTask = true), R.string.ui_working, R.string.ui_end_voice, task = LiveTaskStatus.RUNNING),
            Case(active.copy(hasPhoneTask = true), R.string.ui_waiting_for_voice, R.string.ui_end_voice,
                task = LiveTaskStatus.WAITING_FOR_VOICE),
            Case(idle.copy(phase = LiveVoicePhase.Error), R.string.ui_voice_disconnected, R.string.gpt_live_widget_reconnect),
        )
        for (language in listOf("en", "zh-Hant", "zh-Hans")) instrumentation.runOnMainSync {
            val config = Configuration(target.resources.configuration).apply {
                fontScale = 2f
                setLocale(Locale.forLanguageTag(language))
            }
            val context = target.createConfigurationContext(config)
            for ((voice, status, action, issue, task) in cases) {
                val root = GptLiveWidget.views(context, voice, issue, task).apply(context, AppWidgetHostView(context))
                val button = root.findViewById<Button>(R.id.widget_button)
                val state = root.findViewById<TextView>(R.id.widget_status)
                val label = root.findViewById<TextView>(R.id.widget_action)
                assertEquals(context.getString(status), state.text.toString())
                assertEquals(context.getString(action), label.text.toString())
                assertTrue(button.hasOnClickListeners())
                assertEquals(context.getString(R.string.gpt_live_widget_accessibility, state.text, label.text), button.contentDescription)
                assertTrue(ColorUtils.calculateContrast(state.currentTextColor, root.backgroundTintList!!.defaultColor) >= 7.0)
                assertTrue(ColorUtils.calculateContrast(label.currentTextColor, label.backgroundTintList!!.defaultColor) >= 7.0)
                for ((width, height) in listOf(180 to 110, 224 to 276)) {
                    fun px(dp: Int) = (context.resources.displayMetrics.density * dp).roundToInt()
                    root.measure(MeasureSpec.makeMeasureSpec(px(width), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(px(height), MeasureSpec.EXACTLY))
                    root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                    assertEquals(root.width, button.width)
                    assertEquals(root.height, button.height)
                    for (text in listOf(root.findViewById<TextView>(R.id.widget_name), state, label)) {
                        val message = "Clipped ${text.text} at ${width}x${height}dp ($language)"
                        val layout = text.layout
                        assertEquals(message, text.text.length, layout.getLineEnd(layout.lineCount - 1))
                        assertEquals(message, 0, layout.getEllipsisCount(layout.lineCount - 1))
                        assertTrue("$message layout=${layout.height} available=${text.height}", layout.height <= text.height - text.compoundPaddingTop - text.compoundPaddingBottom)
                        for (i in 0 until layout.lineCount) assertTrue(message, layout.getLineMax(i) <= layout.width + 1)
                    }
                }
            }
        }
    }
}
