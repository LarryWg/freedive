package dev.freedive

import android.content.Intent
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PipHistoryTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val kept = context.keepTaskHistory
    private val start = PipHistory.startGoal
    private lateinit var host: PipHistory

    @After fun close() {
        inst.runOnMainSync {
            if (::host.isInitialized) host.finish()
            PipHistory.startGoal = start
        }
        context.taskHistory.clear()
        context.keepTaskHistory = kept
    }

    @Test fun listsASavedTaskAndRunAgainStartsANewGoal() {
        context.keepTaskHistory = true
        context.taskHistory.clear()
        context.taskHistory.add(TaskRecord("Open Example Clock", System.currentTimeMillis() - 60_000, 3_000,
            TaskOutcome.CHECK, null, "Example · model-1", 1, listOf("Open Example Clock")))
        val started = mutableListOf<String>()
        PipHistory.startGoal = { started.add(it); false }
        host = inst.startActivitySync(Intent(context, PipHistory::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as PipHistory
        host.awaitCommandFocus()
        val list = host.findViewById<LinearLayout>(R.id.history_list)
        val deadline = SystemClock.uptimeMillis() + 5_000
        var rows = 0
        while (rows == 0 && SystemClock.uptimeMillis() < deadline) {
            inst.runOnMainSync { rows = list.childCount }
            SystemClock.sleep(20)
        }
        inst.runOnMainSync {
            assertTrue(host.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertEquals(1, list.childCount)
            val row = list.getChildAt(0) as Button
            assertTrue(row.text.startsWith("Open Example Clock"))
            row.performClick()
        }
        inst.waitForIdleSync()
        inst.runOnMainSync {
            val dialog = checkNotNull(host.details)
            assertTrue(dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            dialog.findViewById<Button>(R.id.history_run_again).performClick()
            assertEquals(listOf("Open Example Clock"), started)
        }
    }
}
