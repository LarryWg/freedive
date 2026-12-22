package dev.freedive

import android.app.UiAutomation
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class ReachSheetTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val config = Configurator.getInstance()
    private val flags = config.uiAutomationFlags
    private val activity = "${inst.context.packageName}/dev.freedive.ReachTargetActivity"
    private lateinit var device: UiDevice
    private lateinit var service: ControlService

    @Before fun open() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        device = UiDevice.getInstance(inst)
        service = device.awaitControl()
        device.executeShellCommand("am start -W -S -n $activity")
        check(device.wait(Until.hasObject(By.text("Ready")), 5_000))
        inst.runOnMainSync { check(service.showHandle()) }
        device.awaitFixtureSource(service.tree)
    }

    @After fun close() {
        if (::device.isInitialized) {
            inst.runOnMainSync { if (::service.isInitialized) service.hide() }
            device.pressHome()
            config.uiAutomationFlags = flags
        }
    }

    private fun choices(): List<String> {
        var labels = emptyList<String>()
        inst.runOnMainSync { labels = service.reach?.choices.orEmpty() }
        return labels
    }

    private fun openReach() {
        inst.runOnMainSync { check(service.openReach()) }
        val until = SystemClock.uptimeMillis() + 5_000
        while ("Sort" !in choices()) {
            check(SystemClock.uptimeMillis() < until) { "Reach never listed the toolbar: ${choices()}" }
            SystemClock.sleep(50)
        }
    }

    private fun choose(label: String): Boolean {
        var accepted = false
        inst.runOnMainSync { accepted = service.reach?.choose(label) == true }
        return accepted
    }

    @Test fun aMirroredControlTapsTheRealOne() {
        openReach()
        assertTrue("Menu" in choices())
        assertTrue(choose("Sort"))
        assertTrue(device.wait(Until.hasObject(By.text("Sorted")), 3_000))
    }

    @Test fun aControlThatChangesBeforeTheTapIsNotClicked() {
        openReach()
        device.executeShellCommand("am start -W --activity-single-top -n $activity --es label Filters")
        check(device.wait(Until.hasObject(By.text("Filters")), 3_000))
        choose("Sort")
        SystemClock.sleep(1_500)
        assertFalse(device.hasObject(By.text("Sorted")))
        assertFalse(device.hasObject(By.text("Filtered")))
        assertTrue(device.hasObject(By.text("Ready")))
        assertFalse("Sort" in choices())
    }
}
