package dev.freedive

import android.view.KeyEvent
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

@SdkSuppress(minSdkVersion = 31)
class GuidePagesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val fixture = instrumentation.context.packageName
    private val assistant = "dev.freedive.assistant"
    private val previous = By.pkg(assistant).desc("Previous page of labels")
    private val next = By.pkg(assistant).desc("Next page of labels")
    private val field = By.pkg(assistant).clazz("android.widget.EditText")
    private val highlight = By.pkg(assistant).desc("Highlighted label")
    private var launched = false

    private fun control(text: String) = By.pkg(assistant).text(text)
    private fun visible(selector: BySelector) =
        checkNotNull(device.wait(Until.findObject(selector), 5000)) { "Missing $selector" }

    @Before fun launch() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("guide") == "true")
        check(device.executeShellCommand("getprop ro.boot.qemu").trim() == "1")
        check(device.executeShellCommand("settings get secure voice_interaction_service").trim()
            .startsWith("$assistant/"))
        device.executeShellCommand("am start -W -n $fixture/dev.freedive.GuideLabelsActivity")
        visible(By.pkg(fixture).text("Camera"))
        launched = true
    }

    private fun browse() {
        device.openGuideTools()
        visible(control("Labels")).click()
        visible(control("Labels 1 to 8 of 17. Tap to highlight."))
        assertFalse(visible(previous).isEnabled)
        assertTrue(visible(next).isEnabled)
    }

    private fun stop() {
        visible(control("Stop")).click()
        assertTrue(device.wait(Until.gone(field), 3000))
        visible(By.pkg(fixture).text("Camera"))
        assertFalse(device.hasObject(By.pkg(fixture).text("Activated")))
    }

    @After fun close() {
        if (!launched) return
        if (device.hasObject(control("Stop"))) stop()
        if (device.hasObject(By.pkg(fixture))) device.pressBack()
    }

    @Test fun findMatchesAWholeSettingsLabelWithoutApprovingIt() {
        val label = "Network & internet"
        val center = visible(By.pkg(fixture).text(label)).visibleCenter
        device.openGuideTools()
        visible(control("Labels"))
        visible(field).text = "Where is $label?"
        visible(control("Find")).click()
        visible(control("Found in the snapshot. Stop to return to the app."))
        assertTrue(visible(highlight).visibleBounds.contains(center.x, center.y))
        assertFalse(device.hasObject(control("Allow once")))
        for (text in listOf("Find Network & Camera", "Find $label then open camera")) {
            visible(field).text = text
            visible(control("Find")).click()
            visible(By.pkg(assistant).textStartsWith("Try “Where is Search?"))
            assertFalse(device.hasObject(highlight))
            assertFalse(device.hasObject(control("Allow once")))
        }
        stop()
    }

    @Test fun aPartiallyClippedLabelCannotBeHighlightedOrMarked() {
        browse()
        visible(field).text = "Tile 14"
        visible(control("Tile 14").clazz("android.widget.Button")).click()
        val clipped = control("Scroll to show the full label, then ask again.")
        visible(clipped)
        assertFalse(device.hasObject(highlight))
        for (query in listOf("Where is Tile 14?", "Circle Tile 14")) {
            visible(field).text = query
            visible(control("Find")).click()
            visible(clipped)
            assertFalse(device.hasObject(highlight))
            assertFalse(device.hasObject(By.pkg(assistant).desc("Screen annotation")))
            assertFalse(device.hasObject(control("Allow once")))
        }
        stop()
    }

    @Test fun switchingAfterPointingClearsTheGuide() {
        device.openGuideTools()
        visible(control("Labels"))
        visible(field).text = "Point to Tile 5"
        visible(control("Find")).click()
        visible(By.pkg(assistant).desc("Screen annotation"))
        device.executeShellCommand("am start -W -a android.settings.SETTINGS")
        verifySwitch()
    }

    @Test fun switchingDuringCaptureClearsTheGuide() {
        device.executeShellCommand("am start -W -S -n $fixture/dev.freedive.GuideLabelsActivity --ez switchOnAssist true")
        visible(By.pkg(fixture).text("Camera"))
        device.pressKeyCode(KeyEvent.KEYCODE_ASSIST)
        verifySwitch()
    }

    private fun verifySwitch() {
        try {
            visible(By.pkg("com.android.settings"))
            device.waitForIdle()
            assertTrue("Stale guide after switching apps", device.wait(Until.gone(By.pkg(assistant)), 3000))
        } finally {
            device.findObject(control("Stop"))?.click()
            if (device.hasObject(By.pkg("com.android.settings"))) device.pressBack()
        }
    }

    @Test fun pagesReachLastLabelButCanOnlyPointToIt() {
        val camera = visible(By.pkg(fixture).text("Camera")).visibleCenter
        browse()
        visible(next).click()
        visible(control("Labels 9 to 16 of 17. Tap to highlight."))
        assertFalse(visible(control("Weekend × 2")).isEnabled)
        visible(previous).click()
        visible(control("Tile 1"))
        visible(next).click()
        visible(control("Weekend × 2"))
        visible(next).click()
        visible(control("Label 17 of 17. Tap to highlight."))
        assertFalse(visible(next).isEnabled)
        visible(control("Camera")).click()
        assertTrue(visible(highlight).visibleBounds.contains(camera.x, camera.y))
        assertFalse(device.hasObject(previous))
        assertFalse(device.hasObject(next))
        assertFalse(device.hasObject(control("Open it")))
        assertFalse(device.hasObject(control("Allow once")))
        visible(field).text = "Open it"
        visible(control("Find")).click()
        visible(control("Find a target first."))
        assertFalse(device.hasObject(control("Allow once")))
        stop()
    }

    @Test fun editsAndStopResetPagesWithoutExposingPrivateLabelsOrRunningCommands() {
        browse()
        visible(next).click()
        visible(control("Weekend × 2"))
        visible(field).text = "Tile"
        visible(control("Labels 1 to 8 of 14. Tap to highlight."))
        assertFalse(visible(previous).isEnabled)
        visible(next).click()
        visible(control("Tile 10"))
        visible(field).text = "Weekend"
        assertFalse(visible(control("Weekend × 2")).isEnabled)
        assertFalse(device.hasObject(next))
        visible(control("Find")).click()
        visible(By.pkg(assistant).textStartsWith("Multiple matches"))
        for (filter in listOf("Password", "验证码", "Open camera")) {
            visible(field).text = filter
            visible(By.pkg(assistant).textStartsWith("No matching labels"))
            visible(control("Find")).click()
            visible(By.pkg(assistant).textStartsWith("Tap a label or type"))
            assertFalse(device.hasObject(control("Preview")))
            assertFalse(device.hasObject(control("Allow once")))
            assertFalse(device.hasObject(highlight))
        }
        visible(field).text = ""
        visible(next).click()
        visible(control("Weekend × 2"))
        stop()
        browse()
        visible(control("Tile 1"))
        stop()
    }
}
