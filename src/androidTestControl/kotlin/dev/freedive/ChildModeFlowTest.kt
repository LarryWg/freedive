package dev.freedive

import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class ChildModeFlowTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val config = Configurator.getInstance()
    private val flags = config.uiAutomationFlags
    private val original = ModelSession.current
    private lateinit var device: UiDevice
    private lateinit var service: ControlService

    private fun visible(id: String) = checkNotNull(device.wait(Until.findObject(By.res(context.packageName, id)), 10_000)) {
        "Missing $id. Child mode ${ChildPrefs(context).active}, guard ${guard() != null}"
    }

    // Android can reconnect the service while the test runs. Child mode resumes on the new one.
    private fun guard(): ChildGuard? {
        var guard: ChildGuard? = null
        inst.runOnMainSync { guard = ControlService.connected?.child }
        return guard
    }

    @Before fun connect() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        device = UiDevice.getInstance(inst)
        service = device.awaitControl()
        ChildPrefs(context).finish()
        inst.runOnMainSync {
            service.hide()
            ModelSession.current = null
        }
    }

    @After fun restore() {
        if (::service.isInitialized) inst.runOnMainSync {
            val service = ControlService.connected ?: service
            if (service.child != null) service.endChildMode()
            service.hide()
            ModelSession.current = original
        }
        ChildPrefs(context).finish()
        config.uiAutomationFlags = flags
    }

    @Test fun startsWithAPinAndEndsOnlyWithTheSamePin() {
        val host = inst.startActivitySync(Intent(context, ControlActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        inst.runOnMainSync { host.findViewById<View>(R.id.control_tab_child).performClick() }
        val box = host.awaitApp()
        inst.runOnMainSync {
            box.isChecked = true
            host.findViewById<EditText>(R.id.child_pin).setText("2468")
            host.findViewById<EditText>(R.id.child_pin_again).setText("2468")
            host.findViewById<View>(R.id.child_start).performClick()
        }
        assertTrue(ChildPrefs(context).active)
        assertNotNull(guard())
        inst.runOnMainSync {
            assertEquals(View.VISIBLE, host.findViewById<View>(R.id.child_running).visibility)
            assertEquals(View.GONE, (host.findViewById<View>(R.id.child_start).parent as View).visibility)
        }

        // With no model the handle goes straight to the PIN screen.
        val handle = visible("control_handle")
        assertEquals(context.getString(R.string.child_handle), handle.contentDescription)
        handle.click()
        var lock = visible("child_lock")
        fun enter(pin: String) {
            for (digit in pin) checkNotNull(lock.findObject(By.text(digit.toString()))).click()
            checkNotNull(lock.findObject(By.desc(context.getString(R.string.child_done)))).click()
        }
        enter("1357")
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.child_wrong))), 3_000))
        assertTrue(ChildPrefs(context).active)
        assertNotNull(guard())

        checkNotNull(lock.findObject(By.res(context.packageName, "child_cancel"))).click()
        assertTrue(device.wait(Until.gone(By.res(context.packageName, "child_lock")), 3_000))
        assertNotNull(guard())

        visible("control_handle").click()
        lock = visible("child_lock")
        enter("2468")
        val end = SystemClock.uptimeMillis() + 4_000
        while (guard() != null && SystemClock.uptimeMillis() < end) SystemClock.sleep(50)
        assertNull(guard())
        assertFalse(ChildPrefs(context).active)
        assertTrue(device.wait(Until.gone(By.res(context.packageName, "child_lock")), 3_000))
    }
}
