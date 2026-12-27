package dev.freedive

import android.content.Intent
import android.graphics.Rect
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlNodeTest {
    @Test fun aNativeMediaCaptionNeedsFreshReviewAndNeverEnablesScreenshots() {
        checkCaption("A mountain trail at the start of summer", "6 minutes, 14 seconds", "18 thousand views")
    }

    @Test fun aCompactMediaCaptionCannotActAsAnOrdinaryButton() {
        checkCaption("Pine", "14 seconds", "2 views")
    }

    private fun checkCaption(title: String, duration: String, views: String) {
        val description = "$title - $duration -  - Field Notes - $views - 4h ago - play video"
        val replacement = description.replace("14 seconds", "15 seconds")
        val inst = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(inst)
        val pkg = inst.context.packageName
        inst.targetContext.startActivity(Intent().setClassName(pkg, GestureTargetActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("mediaCaption", description).putExtra("replacement", replacement))
        assertTrue(device.wait(Until.hasObject(By.desc(description)), 5000))
        device.waitForIdle(1200)
        val root = checkNotNull(inst.uiAutomation.rootInActiveWindow)
        val node = root.findAccessibilityNodeInfosByText(title).single { it.contentDescription?.toString() == description }
        // UiAutomation may still have the bounds from the first layout.
        assertTrue(node.refresh())
        assertEquals(description, node.contentDescription.toString())
        val bounds = Rect().also(node::getBoundsInScreen)
        fun scan(agent: Boolean = true, clip: Rect = bounds): ControlScan {
            val scan = ControlScan(pkg, node.windowId, mutableListOf(node), fresh = true, agent = agent) { false }
            scan.visit(node, "0.1", clip, true)
            return scan
        }
        val initial = scan()
        val original = initial.screen()
        val row = original.forAgent("Clips").items.single()
        assertEquals(title, row.label)
        assertEquals("Field Notes", row.target.mediaDescription?.publisher)
        assertEquals(Decision.REVIEW, row.tapDecision("Play $title"))
        assertNull(row.target.operation())
        assertFalse(row.target.longClickable)
        assertFalse(original.visionSafe)
        assertFalse("Derived titles cannot authorize gestures", original.canAgentSwipe(row.target))
        assertNull(original.resolve(ControlStep.Tap(title)))
        assertNull(original.resolve(ControlStep.TapAt(bounds.centerX(), bounds.centerY())))
        assertTrue(original.numberedTargets.isEmpty())
        assertTrue(scan(agent = false).screen().numberedTargets.isEmpty())
        val clipped = Rect(bounds).apply { right = centerX() }
        assertTrue(scan(clip = clipped).screen().forAgent("Clips").items.isEmpty())
        assertEquals(node, initial.ready(row.target) { true })
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        assertNull(initial.ready(row.target) { true })
        assertEquals(replacement, node.contentDescription.toString())
        val fresh = scan().screen()
        assertEquals(title, fresh.forAgent("Clips").items.single().label)
        assertFalse(original.stillMatches(fresh))
        assertNull(mediaDescription(SpannableString(description).apply {
            setSpan(StrikethroughSpan(), 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }))
    }

    @Test fun wrappedTextMustBeStaticAndUnambiguousEvenForDocuments() {
        val words = "Alpine walk\nWednesday"
        val node = AccessibilityNodeInfo().apply {
            packageName = "example.viewer"
            className = "android.widget.TextView"
            isVisibleToUser = true
            isEnabled = true
            text = words
            setBoundsInScreen(Rect(20, 40, 380, 180))
        }
        fun read() = node.documentText(listOfNotNull(node.text, node.contentDescription), node.actionList.map { it.id })
        assertNull(controlLabel(words))
        assertEquals("Alpine walk Wednesday", read())
        assertNull(node.documentText(listOf(words), listOf(AccessibilityNodeInfo.ACTION_CLICK)))
        node.isClickable = true
        assertNull(read())
        node.isClickable = false
        node.contentDescription = "Other text"
        assertNull(read())
        node.contentDescription = null
        node.text = SpannableString(words).apply {
            setSpan(StrikethroughSpan(), 0, 6, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        assertNull(read())
    }

    @Test fun aPhotoTimestampIsOmittedWithoutHidingTheImage() {
        val image = AccessibilityNodeInfo().apply { className = "android.widget.ImageView" }
        fun isMetadata(description: String): Boolean {
            image.contentDescription = description
            return image.hasOnlyImageTimestamp(listOf(description))
        }
        val label = "Photo taken on Dec 19, 2026 4:37:44 AM"
        assertNull(controlLabel(label))
        assertTrue(isMetadata(label))
        assertFalse(isMetadata("3829"))
        assertFalse(isMetadata("Sample marker 19, 2026 4:37:44 AM"))
        assertFalse(isMetadata("6239 $label"))
        assertFalse(isMetadata("Passcode $label"))
        image.text = "4192"
        assertFalse(isMetadata(label))
    }

    @Test fun embeddedHomeViewsAreOpaqueButOnlyForAnAgentInTheSameWindow() {
        val widget = AccessibilityNodeInfo().apply {
            className = "android.widget.FrameLayout"
            packageName = "example.forecast"
            text = "Widget contents"
            isVisibleToUser = true
            setBoundsInScreen(Rect(40, 50, 220, 320))
        }
        fun inspect(home: Boolean = true, agent: Boolean = true, window: Int = widget.windowId): ControlScreen {
            val scan = ControlScan("example.launcher", window, mutableListOf(widget), fresh = true, agent = agent) { home }
            scan.visit(widget, "0.1", Rect(0, 0, 600, 1200), true)
            return scan.screen()
        }
        val home = inspect()
        assertFalse(home.visionSafe)
        assertTrue(home.forAgent("Home").items.isEmpty())
        val region = home.targets.single()
        assertFalse(region.available)
        assertEquals("", region.label)
        assertEquals(40, region.left)
        assertEquals(320, region.bottom)
        assertThrows(IllegalArgumentException::class.java) { inspect(home = false) }
        assertThrows(IllegalArgumentException::class.java) { inspect(agent = false) }
        assertThrows(IllegalArgumentException::class.java) { inspect(window = widget.windowId + 1) }
        widget.isPassword = true
        assertThrows(IllegalArgumentException::class.java) { inspect() }
    }

    @Test fun refreshedButtonMustStillHaveOneName() {
        val node = AccessibilityNodeInfo().apply {
            text = "Search"
            contentDescription = "Search"
        }
        assertEquals("Search", node.controlName(editor = false, empty = false, associated = null))
        node.contentDescription = "Send"
        assertThrows(IllegalArgumentException::class.java) {
            node.controlName(editor = false, empty = false, associated = null)
        }
    }

    @Test fun anEditorCannotHideAPrivateLabelBehindItsHint() {
        val node = AccessibilityNodeInfo().apply {
            isEditable = true
            hintText = "Search"
            text = "Search"
            isShowingHintText = true
        }
        val empty = emptyEditor(node.text, node.hintText, node.isShowingHintText)
        assertEquals("Search", node.controlName(editor = true, empty = empty, associated = "Search"))
        assertThrows(IllegalArgumentException::class.java) {
            node.controlName(editor = true, empty = empty, associated = "Password")
        }
        node.contentDescription = "Verification code"
        assertThrows(IllegalArgumentException::class.java) {
            node.controlName(editor = true, empty = empty, associated = "Search")
        }
    }

    @Test fun editedContentNeverBecomesALabel() {
        val node = AccessibilityNodeInfo().apply {
            isEditable = true
            text = "Sea Glass"
            contentDescription = "Sea Glass"
        }
        val empty = emptyEditor(node.text, node.hintText, node.isShowingHintText)
        assertNull(node.controlName(editor = true, empty = empty, associated = null))
        node.hintText = "Search"
        assertEquals("Search", node.controlName(editor = true, empty = empty, associated = null))
    }
}
