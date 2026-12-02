package ai.closepaw.qa

import ai.closepaw.voice.GptLiveAccessibilityShortcutActivity
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

@RunWith(AndroidJUnit4::class)
class GptLiveAccessibilityShortcutTest {
    @Test fun androidCanDiscoverTheVoiceToggleAndReadItsDescription() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val target = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_ACCESSIBILITY_SHORTCUT_TARGET)
            .setPackage(app.packageName)
        val pm = app.packageManager
        @Suppress("DEPRECATION")
        val info = pm.queryIntentActivities(target, PackageManager.GET_META_DATA).single().activityInfo
        assertEquals(GptLiveAccessibilityShortcutActivity::class.java.name, info.name)
        requireNotNull(info.loadXmlMetaData(pm, "android.accessibilityshortcut.target")).use { xml ->
            while (xml.next() != XmlPullParser.START_TAG) Unit
            assertEquals("accessibility-shortcut-target", xml.name)
            for (attribute in listOf("summary", "description")) {
                val id = xml.getAttributeResourceValue("http://schemas.android.com/apk/res/android", attribute, 0)
                assertTrue(app.getString(id).isNotBlank())
            }
        }
    }
}
