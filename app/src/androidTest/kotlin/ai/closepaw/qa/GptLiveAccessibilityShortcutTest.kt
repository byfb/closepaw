package ai.closepaw.qa

import ai.closepaw.R
import ai.closepaw.app.AgentService
import ai.closepaw.voice.GptLiveAccessibilityShortcutActivity
import ai.closepaw.voice.GptLiveButtonSettingsActivity
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Intent
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GptLiveAccessibilityShortcutTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun closePawServiceRequestsTheButtonAndDescribesItsVoiceAction() {
        val manager = app.getSystemService(AccessibilityManager::class.java)
        val service = manager.installedAccessibilityServiceList.single {
            it.resolveInfo.serviceInfo.packageName == app.packageName
        }
        assertEquals(AgentService::class.java.name, service.resolveInfo.serviceInfo.name)
        assertTrue(service.flags and AccessibilityServiceInfo.FLAG_REQUEST_ACCESSIBILITY_BUTTON != 0)
        assertEquals(GptLiveButtonSettingsActivity::class.java.name, service.settingsActivityName)
        val settings = ComponentName(app, GptLiveButtonSettingsActivity::class.java)
        @Suppress("DEPRECATION")
        assertTrue(app.packageManager.getActivityInfo(settings, 0).exported)
        assertEquals(app.getString(R.string.ui_accessibility_voice_toggle), service.loadSummary(app.packageManager))
        assertTrue(!service.loadDescription(app.packageManager).isNullOrBlank())
    }

    @Test fun settingsExplainHowToChangeTheSystemShortcutWithoutStartingACall() {
        ActivityScenario.launch(GptLiveButtonSettingsActivity::class.java).use {
            compose.onNodeWithText(app.getString(R.string.ui_gpt_live_floating_shortcut)).assertExists()
            compose.onNodeWithText(app.getString(R.string.ui_gpt_live_floating_instructions)).assertExists()
            compose.onAllNodes(isToggleable()).assertCountEquals(0)
        }
    }

    @Test fun androidShowsNoSeparateVoiceShortcutTarget() {
        val target = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_ACCESSIBILITY_SHORTCUT_TARGET)
            .setPackage(app.packageName)
        val pm = app.packageManager
        @Suppress("DEPRECATION")
        assertTrue(pm.queryIntentActivities(target, 0).isEmpty())
        val activity = ComponentName(app, GptLiveAccessibilityShortcutActivity::class.java)
        @Suppress("DEPRECATION")
        assertFalse(pm.getActivityInfo(activity, 0).exported)
    }
}
