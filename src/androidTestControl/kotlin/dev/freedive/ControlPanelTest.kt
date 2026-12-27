package dev.freedive

import android.app.UiAutomation
import android.content.res.Configuration
import android.graphics.Rect
import android.net.Uri
import android.view.ContextThemeWrapper
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.Locale
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ControlPanelTest {
    private fun atPhoneSizes(check: ControlViews.(String) -> Unit) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        inst.runOnMainSync {
            for (locale in listOf(Locale.US, Locale.SIMPLIFIED_CHINESE)) {
                for (width in listOf(320, 360, 411)) for (scale in listOf(1f, 1.55f, 2f)) {
                    val config = Configuration(app.resources.configuration).apply {
                        setLocale(locale)
                        screenWidthDp = width
                        fontScale = scale
                    }
                    val context = ContextThemeWrapper(app.createConfigurationContext(config), R.style.Freedive)
                    val ui = ControlViews(context)
                    ui.check("$locale, ${width}dp at $scale")
                }
            }
        }
    }

    @Test fun homeModesFitOnOneLineAtLargeTextSizes() = atPhoneSizes { size ->
        val modes = ChatModes(this) {}
        val width = dp(config.screenWidthDp) - 2 * dp(if (compact) 12 else 16)
        for (selected in ChatMode.entries) {
            modes.select(selected)
            modes.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(600), View.MeasureSpec.AT_MOST))
            modes.layout(0, 0, width, modes.measuredHeight)
            for (mode in ChatMode.entries) {
                val item = modes.findViewById<TextView>(mode.id)
                val label = "$size, ${item.text}"
                assertTrue(label, item.width >= dp(48) && item.height >= dp(48))
                assertEquals(label, 1, item.lineCount)
                assertEquals(label, 0, item.layout.getEllipsisCount(0))
            }
        }
    }

    @Test fun handsFreeLabelsFitWithoutMovingStop() = atPhoneSizes { size ->
        val pill = VoicePill(context, partner = PipButton(context)).apply { options = {} }
        val label = pill.findViewById<TextView>(R.id.pill_message)
        val stop = pill.findViewById<View>(R.id.pill_stop)
        val barWidth = minOf(dp(320), dp(config.screenWidthDp) - dp(48) - 3 * dp(8))
        fun checkLabel(): Rect {
            pill.measure(View.MeasureSpec.makeMeasureSpec(barWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(600), View.MeasureSpec.AT_MOST))
            pill.layout(0, 0, pill.measuredWidth, pill.measuredHeight)
            val room = label.height - label.paddingTop - label.paddingBottom
            val details = "$size, ${label.text} needs ${label.layout.height}px in ${room}px"
            assertTrue(details, label.layout.height <= room)
            assertTrue(details, stop.width >= dp(48) && stop.height >= dp(48))
            return Rect(stop.left, stop.top, stop.right, stop.bottom)
        }
        pill.begin(context.getString(R.string.pip_follow_up_listening),
            context.getString(R.string.pip_follow_up_starting))
        val bounds = checkLabel()
        pill.ready()
        assertEquals(bounds, checkLabel())
        pill.processing()
        assertEquals(bounds, checkLabel())
        pill.reset()
    }

    @Test fun aClippedSearchPreviewCannotAuthorizeRun() =
        search("WILLOW MEADOW NORTHWEST WOODED MEADOW SUMMIT WILLOW MEADOW MOUNTAIN RIDGE", clipped = true)

    @Test fun aFullyVisibleQuickSearchStillUsesRun() = search("Pine Hill", clipped = false)

    private fun search(place: String, clipped: Boolean) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val config = Configurator.getInstance()
        val flags = config.uiAutomationFlags
        val quick = context.quickNavigation
        try {
            config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
            val device = UiDevice.getInstance(inst)
            val service = device.awaitControl()
            check(ModelSession.current == null)
            device.withPreviewSetting("system font_scale", "2.0") {
                check(waitUntil(5_000) { service.resources.configuration.fontScale == 2f })
                device.executeShellCommand("am start -W -S -n ${inst.context.packageName}/dev.freedive.GestureTargetActivity")
                check(device.wait(Until.hasObject(By.text("Ready")), 5_000))
                device.awaitFixtureSource(service.tree)
                inst.interceptSearches { launches ->
                    try {
                        inst.runOnMainSync {
                            context.quickNavigation = true
                            check(service.showHandle())
                            service.open()
                        }
                        fun view(id: String) = By.res(context.packageName, id)
                        val field = checkNotNull(device.wait(Until.findObject(view("screen_text").enabled(true)), 5_000))
                        // Tall phones can fit the entire query even at the largest font.
                        var restoreViewport = {}
                        if (clipped) inst.runOnMainSync {
                            val preview = WindowInspector.getGlobalWindowViews().firstNotNullOf {
                                it.findViewById<TextView>(R.id.screen_progress)
                            }
                            val viewport = preview.parent.parent as ScrollView
                            val height = viewport.layoutParams.height
                            viewport.layoutParams = viewport.layoutParams.apply {
                                this.height = preview.lineHeight + preview.paddingTop + preview.paddingBottom
                            }
                            restoreViewport = {
                                viewport.layoutParams = viewport.layoutParams.apply { this.height = height }
                            }
                        }
                        field.text = "Search Maps for $place"
                        check(device.wait(Until.hasObject(view("screen_progress").textContains(place)), 3_000))
                        device.waitForIdle()
                        inst.runOnMainSync {
                            val preview = WindowInspector.getGlobalWindowViews().firstNotNullOf {
                                it.findViewById<TextView>(R.id.screen_progress)
                            }
                            val shown = Rect()
                            check(preview.getLocalVisibleRect(shown))
                            check(clipped == (shown.bottom < preview.height - preview.paddingBottom))
                        }
                        device.findObject(view("screen_submit")).click()
                        inst.runOnMainSync { restoreViewport() }
                        device.waitForIdle()
                        if (!clipped) {
                            val launch = checkNotNull(launches.poll(5, TimeUnit.SECONDS))
                            assertTrue(launch.data == Uri.parse("geo:0,0?q=${Uri.encode(place)}"))
                            assertNull(launches.poll(350, TimeUnit.MILLISECONDS))
                            return@interceptSearches
                        }
                        assertTrue("Missing review", waitUntil(5_000) {
                            var review = false
                            inst.runOnMainSync {
                                review = WindowInspector.getGlobalWindowViews().any {
                                    it.findViewById<View>(R.id.screen_approve)?.isShown == true
                                }
                            }
                            review || launches.isNotEmpty()
                        })
                        assertNull("Run launched a clipped query", launches.poll(1_200, TimeUnit.MILLISECONDS))
                        inst.runOnMainSync {
                            val panel = WindowInspector.getGlobalWindowViews().single { it.id == R.id.screen_panel }
                            assertTrue("Review clipped the query", panel.findViewById<TextView>(R.id.screen_progress).fullyReadable())
                            assertTrue("Approval off screen", panel.findViewById<TextView>(R.id.screen_approve).fullyReadable())
                        }
                    } finally {
                        inst.runOnMainSync {
                            service.hide()
                            context.quickNavigation = quick
                        }
                    }
                }
            }
        } finally {
            config.uiAutomationFlags = flags
        }
    }
}
