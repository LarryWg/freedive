package dev.freedive

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue

internal const val TEST_JPEG_HEADER = "data:image/jpeg\u003bbase64,"
internal const val TEST_JPEG = TEST_JPEG_HEADER + "AAAA"
internal const val CHANGED_JPEG = TEST_JPEG_HEADER + "BBBB"

// Wait for restored preferences before instrumentation can terminate the app.
internal fun Context.flushControlOptions() {
    check(getSharedPreferences("control_options", Context.MODE_PRIVATE).edit().commit())
}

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

internal fun UiDevice.awaitPipHome() {
    val app = InstrumentationRegistry.getInstrumentation().targetContext
    val home = By.res(app.packageName, "chat_menu")
    val later = By.pkg(app.packageName).clazz("android.widget.Button").text(app.getString(R.string.intro_skip))
    check(waitUntil(8_000) { hasObject(home) || hasObject(later) }) { "Missing setup or chat" }
    if (!hasObject(home)) {
        waitForIdle(1_200)
        checkNotNull(findObject(later)).click()
        check(wait(Until.hasObject(home), 8_000)) { "Chat did not open after setup" }
    }
}

// On first launch the wizard finishes the launcher and opens a new home.
internal fun Instrumentation.afterPipSetup(launched: Activity): Activity {
    if (launched !is ControlActivity) return launched
    waitForIdleSync()
    if (!launched.isFinishing && !launched.isDestroyed) return launched
    val next = addMonitor(ControlActivity::class.java.name, null, false)
    try {
        UiDevice.getInstance(this).awaitPipHome()
        return checkNotNull(waitForMonitorWithTimeout(next, 5_000)) { "Missing chat activity after setup" }
    } finally {
        removeMonitor(next)
    }
}

// One check right after an event cannot prove that something stays absent.
internal fun holds(window: Long, condition: () -> Boolean) = !waitUntil(window) { !condition() }

internal fun UiDevice.enableIndex(enabled: Boolean) {
    val inst = InstrumentationRegistry.getInstrumentation()
    val target = "${inst.context.packageName}/dev.freedive.GestureTargetActivity"
    executeShellCommand("am start -W -f 0x10008000 -n $target --ez testSearch $enabled")
    pressHome()
    waitForIdle()
    check(waitUntil(3_000) { (inst.targetContext.agentDirectory().entries().uniqueApp("Meadow Index") != null) == enabled })
}

internal fun UiObject2.whileHeld(cancel: Boolean = false, checkDown: () -> Unit) {
    val inst = InstrumentationRegistry.getInstrumentation()
    val input = inst.getUiAutomation(Configurator.getInstance().uiAutomationFlags)
    val point = visibleCenter
    val name = if (cancel) resourceName else null
    val start = SystemClock.uptimeMillis()
    fun send(action: Int) {
        val touch = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, point.x.toFloat(), point.y.toFloat(), 0)
        try {
            touch.source = InputDevice.SOURCE_TOUCHSCREEN
            // Android can retire the touch stream when Stop removes its window on DOWN.
            check(input.injectInputEvent(touch, true) || action == MotionEvent.ACTION_CANCEL && name != null &&
                !UiDevice.getInstance(inst).hasObject(By.res(name)))
        } finally {
            touch.recycle()
        }
    }
    send(MotionEvent.ACTION_DOWN)
    try {
        checkDown()
    } finally {
        send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP)
    }
}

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

// UI Automator can report idle while Android is still animating the app window.
internal fun ControlTree.settledFixture(source: SelectionSource): ControlScreen {
    var previous: ControlScreen? = null
    return checkNotNull(waitFor(4_000) {
        val page = agentSnapshot(source) { true }
        val ready = page?.takeIf { it == previous && it.targets.isNotEmpty() }
        previous = page
        ready
    }) { "The fixture never reached a stable layout" }
}

internal fun ControlService.awaitKeyboard(showing: Boolean) {
    check(waitUntil(4_000) { keyboardVisible(onFailure = !showing) == showing }) {
        "The keyboard never reached visible=$showing"
    }
}

internal fun UiDevice.withTypedEditor(service: ControlService, run: (UiObject2) -> Unit) {
    assumeTrue(executeShellCommand("pm path dev.freedive").startsWith("package:"))
    openTypedApp()
    // Android 12 drops taps while the task snapshot still covers the focused app.
    check(waitUntil(5_000) {
        service.tree.launchWindow().destination?.packageName == "dev.freedive" &&
            "SnapshotStartingWindow" !in executeShellCommand("dumpsys input")
    }) { "The typed app is still covered or unfocused" }
    val field = By.res("dev.freedive", "command").enabled(true)
    val editor = checkNotNull(wait(Until.findObject(field), 5_000))
    editor.click()
    try {
        if (executeShellCommand("settings get secure show_ime_with_hard_keyboard").trim() == "1") {
            service.awaitKeyboard(true)
        }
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

// Android 13 can leave a dead binding if instrumentation kills the service during startup.
internal fun UiDevice.benchmarkControl(enable: Boolean) {
    val key = "secure enabled_accessibility_services"
    val forwarder = "com.google.androidenv.accessibilityforwarder"
    val peer = "$forwarder/$forwarder.AccessibilityForwarder"
    val both = "$peer:dev.freedive.control/dev.freedive.ControlService"
    val current = executeShellCommand("settings get $key").trim().split(':').joinToString(":") {
        if (it == "$forwarder/.AccessibilityForwarder") peer else it
    }
    check(current == peer || current == both) { "Use a dedicated emulator with the official forwarder." }
    val services = if (enable) both else peer
    executeShellCommand("settings put $key $services")
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    check(waitUntil(10_000) {
        var connected = false
        instrumentation.runOnMainSync { connected = ControlService.connected != null }
        connected == enable
    }) { "Control connection did not change" }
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

internal fun UiDevice.enablePanel(value: Boolean) {
    val inst = InstrumentationRegistry.getInstrumentation()
    val context = inst.targetContext
    val component = "${inst.context.packageName}/dev.freedive.GestureTargetActivity"
    executeShellCommand("am start -W -f 0x10008000 -n $component --ez testPanel $value")
    pressHome()
    waitForIdle()
    check(waitUntil(3_000) { (context.agentDirectory().entries().uniqueApp("Orchard Gallery") != null) == value })
}
