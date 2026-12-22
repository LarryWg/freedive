package dev.freedive

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Test

@SdkSuppress(minSdkVersion = 29)
class InteractionTimingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var root: View

    private fun labels(view: View = root): List<TextView> = when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { labels(view.getChildAt(it)) }
        else -> emptyList()
    }

    // Time the handler and the frame separately. Exclude lookup and user think time.
    private fun measure(label: String, expected: String, edit: Boolean, round: Int): Pair<Long, Long> {
        val committed = CountDownLatch(1)
        var start = 0L
        var handled = 0L
        var frame = 0L
        instrumentation.runOnMainSync {
            val control = if (edit) root.findViewById<EditText>(R.id.command)
                else labels().filterIsInstance<Button>().single { it.text == label && it.isShown }
            check(control.isEnabled && control.isHardwareAccelerated)
            root.viewTreeObserver.registerFrameCommitCallback {
                frame = SystemClock.elapsedRealtimeNanos() - start
                committed.countDown()
            }
            start = SystemClock.elapsedRealtimeNanos()
            if (control is EditText) control.text.replace(0, control.length(), label)
            else control.performClick()
            handled = SystemClock.elapsedRealtimeNanos() - start
            if (control is EditText) check(control.text.toString() == label) {
                "Edit failed for $label in round $round, attached=${control.isAttachedToWindow}"
            }
        }
        assertTrue("Frame timed out for $label", committed.await(3, TimeUnit.SECONDS))
        instrumentation.runOnMainSync {
            val result = if (edit) {
                val text = root.findViewById<EditText>(R.id.command).text.toString()
                check(text == label) { "Edit changed after frame for $label in round $round, focused=${root.hasWindowFocus()}" }
                check(!root.findViewById<View>(R.id.confirm).isEnabled) { "Confirm enabled for draft $label" }
                root.findViewById<TextView>(R.id.status).takeIf { it.text.contains(expected) }
            } else labels().firstOrNull { it.text.contains(expected) && it.isShown }
            check(result != null && result.getGlobalVisibleRect(android.graphics.Rect())) {
                "Expected visible result after $label, present=${result != null}, focused=${root.hasWindowFocus()}"
            }
        }
        return handled / 1000 to frame / 1000
    }

    @Test fun warmInteractions() = runSteps(listOf(
        "Where is Tide?" to "Found Tide",
        "Open it" to "Open Tide",
        "Allow once" to "High water at noon",
        "Open Reef" to "Open Reef in",
        "Stop" to "Stopped"
    ))

    @Test fun warmEdits() = runSteps(listOf(
        "Where" to "Preview",
        "Where is R" to "Preview",
        "Where is Ree" to "Preview",
        "Where is Reef" to "Preview",
        "打开潮汐" to "Preview",
        "Open camera" to "Preview",
        "18 × 4" to "= 72",
        "5 miles to km" to "km"
    ), edit = true)

    private fun runSteps(steps: List<Pair<String, String>>, edit: Boolean = false) {
        val context = instrumentation.targetContext
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        try {
            root = activity.window.decorView
            activity.awaitCommandFocus()
            instrumentation.runOnMainSync { activity.findViewById<android.widget.CheckBox>(R.id.quick_run).isChecked = false }
            val samples = steps.associate { it.first to mutableListOf<Pair<Long, Long>>() }
            repeat(35) { round ->
                for ((label, expected) in steps) {
                    val times = measure(label, expected, edit, round)
                    if (edit && round == 0 && label == steps.first().first) {
                        instrumentation.sendStatus(0, android.os.Bundle().apply {
                            putString("stream", "first_edit_us handler=${times.first} frame=${times.second}\n")
                        })
                    }
                    if (round >= 5) samples.getValue(label).add(times)
                }
            }
            for ((name, results) in samples) {
                val handler = results.map { it.first }.sorted()
                val frame = results.map { it.second }.sorted()
                val report = "$name n=30 p50/p95 in us handler=${handler[14]}/${handler[28]} frame=${frame[14]}/${frame[28]}"
                instrumentation.sendStatus(0, android.os.Bundle().apply {
                    val raw = if (InstrumentationRegistry.getArguments().getString("raw") == "true") {
                        results.joinToString(" ", prefix = "samples ") { (handlerUs, frameUs) -> "$handlerUs/$frameUs" } + "\n"
                    } else ""
                    putString("stream", "$report\n$raw")
                })
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
