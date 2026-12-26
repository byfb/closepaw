package ai.closepaw.qa

import ai.closepaw.R
import ai.closepaw.app.AgentService
import ai.closepaw.app.accessibilitySettingsIntent
import ai.closepaw.voice.GptLiveAccessibilityShortcutActivity
import ai.closepaw.voice.GptLiveButtonSettingsActivity
import ai.closepaw.voice.accessibilityOptions
import ai.closepaw.voice.readAccessibilityOptions
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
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

    @Test fun automationRetainsItsMasterSwitchWithoutRequestingAButton() {
        val manager = app.getSystemService(AccessibilityManager::class.java)
        val service = manager.installedAccessibilityServiceList.single {
            it.resolveInfo.serviceInfo.packageName == app.packageName
        }
        assertEquals(AgentService::class.java.name, service.resolveInfo.serviceInfo.name)
        assertEquals(0, service.flags and AccessibilityServiceInfo.FLAG_REQUEST_ACCESSIBILITY_BUTTON)
        assertEquals(GptLiveButtonSettingsActivity::class.java.name, service.settingsActivityName)
        val settings = ComponentName(app, GptLiveButtonSettingsActivity::class.java)
        @Suppress("DEPRECATION")
        assertTrue(app.packageManager.getActivityInfo(settings, 0).exported)
        assertEquals(app.getString(R.string.ui_accessibility_master), service.loadSummary(app.packageManager))
        assertTrue(!service.loadDescription(app.packageManager).isNullOrBlank())
    }

    @Test fun androidOffersOneIndependentPawTarget() {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_ACCESSIBILITY_SHORTCUT_TARGET)
            .setPackage(app.packageName)
        @Suppress("DEPRECATION")
        val entry = app.packageManager.queryIntentActivities(intent, PackageManager.GET_META_DATA).single().activityInfo
        assertTrue(entry.exported)
        assertEquals(GptLiveAccessibilityShortcutActivity::class.java.name, entry.name)
        assertEquals(app.getString(R.string.gpt_live_accessibility_name), entry.loadLabel(app.packageManager))
        assertEquals(R.xml.gpt_live_accessibility_shortcut, entry.metaData.getInt("android.accessibilityshortcut.target"))
    }

    @Test fun settingsOfferBothControlsWithoutChangingEitherAssignment() {
        val before = app.readAccessibilityOptions()
        ActivityScenario.launch(GptLiveButtonSettingsActivity::class.java).use {
            compose.onNodeWithText(app.getString(R.string.app_name)).assertHasClickAction()
            compose.onNodeWithText(app.getString(R.string.gpt_live_accessibility_name)).assertHasClickAction()
            compose.onAllNodes(isToggleable()).assertCountEquals(0)
        }
        assertEquals(before, app.readAccessibilityOptions())
    }

    @Test fun eachSettingsRouteHighlightsOnlyItsOwnComponent() {
        listOf(AgentService::class.java, GptLiveAccessibilityShortcutActivity::class.java).forEach { target ->
            val intent = accessibilitySettingsIntent(app, target)
            assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, intent.action)
            assertEquals(ComponentName(app, target).flattenToString(), intent.getStringExtra(":settings:fragment_args_key"))
        }
    }

    @Test fun pawVisibilityAndAutomationAreIndependentWithOrWithoutOtherButtons() {
        val service = ComponentName(app, AgentService::class.java)
        val paw = ComponentName(app, GptLiveAccessibilityShortcutActivity::class.java)
        val old = service.flattenToString()
        val other = "another.app/another.app.Shortcut"
        for (enabled in listOf(true, false)) {
            val hidden = app.accessibilityOptions(enabled, null)
            assertEquals(enabled, hidden.serviceEnabled)
            assertEquals(false, hidden.pawAssigned)
            assertFalse(hidden.serviceButtonAssigned)
            val legacy = app.accessibilityOptions(enabled, "$other:$old")
            assertEquals(false, legacy.pawAssigned)
            assertTrue(legacy.serviceButtonAssigned)
            val both = app.accessibilityOptions(enabled, "$old:${paw.flattenToShortString()}:$other")
            assertEquals(enabled, both.serviceEnabled)
            assertEquals(true, both.pawAssigned)
            assertTrue(both.serviceButtonAssigned)
            val onlyPaw = app.accessibilityOptions(enabled, paw.flattenToString())
            assertEquals(enabled, onlyPaw.serviceEnabled)
            assertEquals(true, onlyPaw.pawAssigned)
            assertFalse(onlyPaw.serviceButtonAssigned)
        }
    }
}
