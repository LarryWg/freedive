package dev.freedive

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue

// Polls instead of sleeping for a fixed time. Returns null once the timeout passes.
internal fun <T : Any> waitFor(timeout: Long, value: () -> T?): T? {
    val end = SystemClock.uptimeMillis() + timeout
    while (true) {
        value()?.let { return it }
        if (SystemClock.uptimeMillis() >= end) return null
        SystemClock.sleep(40)
    }
}

internal fun waitUntil(timeout: Long, condition: () -> Boolean) = waitFor(timeout) { true.takeIf { condition() } } == true

// One check right after an event cannot prove that something stays absent.
internal fun holds(window: Long, condition: () -> Boolean) = !waitUntil(window) { !condition() }

// The typed variant provides a real editor in a different Android window.
internal fun UiDevice.openTypedApp() {
    executeShellCommand("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
        "-f 0x10200000 --activity-single-top -n dev.freedive/.MainActivity")
}

internal fun UiDevice.awaitFixtureSource(tree: ControlTree): SelectionSource {
    val fixture = InstrumentationRegistry.getInstrumentation().context.packageName
    waitForIdle()
    return checkNotNull(wait({ tree.selectionSource()?.takeIf { it.packageName == fixture } }, 5_000)) {
        "Control could not read the active window for $fixture"
    }
}

internal fun ControlService.awaitKeyboard(showing: Boolean) {
    check(waitUntil(4_000) { keyboardVisible(onFailure = !showing) == showing }) {
        "The keyboard never reached visible=$showing"
    }
}

internal fun UiDevice.withTypedEditor(service: ControlService, run: (UiObject2) -> Unit) {
    assumeTrue(executeShellCommand("pm path dev.freedive").startsWith("package:"))
    openTypedApp()
    val field = By.res("dev.freedive", "command")
    val editor = checkNotNull(wait(Until.findObject(field), 5_000))
    editor.click()
    try {
        editor.text = "cat"
        waitForIdle()
        if (service.keyboardVisible()) pressBack()
        service.awaitKeyboard(false)
        waitForIdle()
        check(editor.text == "cat")
        run(editor)
    } finally {
        findObject(field)?.takeIf { it.text == "cat" || it.text == "dog" }?.text = ""
    }
}

// Instrumentation can detach the service. Never replace another accessibility service.
internal fun UiDevice.awaitControl(): ControlService {
    // Android 12 shares cached nodes between UiAutomation and the service. Use the same view tree.
    if (android.os.Build.VERSION.SDK_INT < 33) setCompressedLayoutHierarchy(true)
    val key = "secure enabled_accessibility_services"
    val component = "dev.freedive.control/dev.freedive.ControlService"
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    fun current(): ControlService? {
        var value: ControlService? = null
        instrumentation.runOnMainSync { value = ControlService.connected }
        return value
    }
    check(executeShellCommand("settings get $key").trim() == component) {
        "Use a dedicated device with only Freedive Control enabled."
    }
    current()?.let { return it }
    try {
        executeShellCommand("settings delete $key")
        waitUntil(3_000) { component !in executeShellCommand("dumpsys accessibility") }
    } finally {
        executeShellCommand("settings put $key $component")
    }
    return checkNotNull(waitFor(8_000, ::current)) { "Control did not reconnect" }
}
