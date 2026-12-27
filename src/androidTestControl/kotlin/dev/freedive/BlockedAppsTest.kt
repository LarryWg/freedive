package dev.freedive

import android.app.Activity
import android.content.Intent
import android.widget.CheckedTextView
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.view.children
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class BlockedAppsTest {
    @Test fun blockingAnAppRemovesItFromPipAndFilteringKeepsTheChoice() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val device = UiDevice.getInstance(inst)
        val fixture = inst.context.packageName
        val previous = context.blockedApps
        assumeTrue(fixture !in previous)
        val enabled = context.agentDirectory().entries().uniqueApp("Meadow Index") != null
        var host: Activity? = null
        try {
            if (!enabled) device.enableIndex(true)
            val page = inst.startActivitySync(Intent(context, BlockedApps::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            host = page
            page.awaitCommandFocus()
            val row = checkNotNull(waitFor(8_000) {
                var match: CheckedTextView? = null
                inst.runOnMainSync {
                    val list = page.findViewById<LinearLayout>(R.id.pip_app_list)
                    match = list.children.filterIsInstance<CheckedTextView>()
                        .singleOrNull { it.text.toString() == "Meadow Index" }
                }
                match
            })
            inst.runOnMainSync {
                val search = page.findViewById<EditText>(R.id.pip_app_filter)
                assertFalse(row.isChecked)
                assertTrue(row.filterTouchesWhenObscured)
                row.performClick()
                assertTrue(row.isChecked)
                search.setText("absent sample")
                assertFalse(row.isShown)
                search.setText(fixture)
                assertTrue(row.isShown && row.isChecked)
                assertEquals(previous + fixture, context.blockedApps)
            }
            assertFalse(context.agentDirectory().entries().any { it.packageName == fixture })
            inst.runOnMainSync { row.performClick() }
            assertEquals(previous, context.blockedApps)
            assertEquals(fixture, context.agentDirectory().entries().uniqueApp("Meadow Index")?.packageName)
        } finally {
            inst.runOnMainSync {
                host?.finish()
                if (!context.pipAllows(fixture)) context.setAppBlocked(fixture, false)
            }
            context.flushControlOptions()
            if (!enabled) device.enableIndex(false)
        }
    }
}
