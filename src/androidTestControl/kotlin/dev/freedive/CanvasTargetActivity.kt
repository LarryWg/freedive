package dev.freedive

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

// A separate app that draws unlabeled targets, like a game or canvas, and names the one it received.
// The test APK has no Kotlin runtime, so overrides keep platform parameters nullable.
class CanvasTargetActivity : Activity() {
    companion object {
        const val SHIFT = "dev.freedive.test.SHIFT_CANVAS"
    }

    private val upper = floatArrayOf(.3f, .35f)
    private val lower = floatArrayOf(.7f, .65f)
    private var coralAt = upper
    private var blueAt = lower
    private var page: FrameLayout? = null
    private var coral: View? = null
    private var blue: View? = null
    private val shift = object : BroadcastReceiver() {
        // Swap colors without a layout pass, so only the pixels change.
        override fun onReceive(context: Context?, intent: Intent?) {
            val first = coralAt
            coralAt = blueAt
            blueAt = first
            val shape = coral?.background
            coral?.background = blue?.background
            blue?.background = shape
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (intent.getBooleanExtra("secure", false)) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = FrameLayout(this)
        root.setBackgroundColor(0xFFF7F3EA.toInt())
        val first = circle(0xFFFF6F61.toInt())
        val second = circle(0xFF3D7BD9.toInt())
        root.addView(first)
        root.addView(second)
        val status = TextView(this)
        status.text = "Ready"
        status.textSize = 20f
        root.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        page = root
        coral = first
        blue = second
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            place(first, upper)
            place(second, lower)
        }
        root.setOnTouchListener { _, event ->
            if (event?.actionMasked == MotionEvent.ACTION_UP) {
                status.text = if (hit(event, coralAt)) "Coral" else if (hit(event, blueAt)) "Blue" else "Missed"
            }
            true
        }
        setContentView(root)
        registerReceiver(shift, IntentFilter(SHIFT), RECEIVER_EXPORTED)
    }

    override fun onDestroy() {
        unregisterReceiver(shift)
        super.onDestroy()
    }

    private fun circle(color: Int): View {
        val shape = GradientDrawable()
        shape.shape = GradientDrawable.OVAL
        shape.setColor(color)
        val view = View(this)
        view.background = shape
        return view
    }

    private fun radius(): Float {
        val root = page ?: return 0f
        return root.width * .12f
    }

    private fun hit(event: MotionEvent?, at: FloatArray): Boolean {
        val root = page ?: return false
        if (event == null) return false
        val dx = (event.x - root.width * at[0]).toDouble()
        val dy = (event.y - root.height * at[1]).toDouble()
        return Math.hypot(dx, dy) <= radius()
    }

    private fun place(view: View?, at: FloatArray) {
        val root = page ?: return
        val circle = view ?: return
        val size = (radius() * 2).toInt()
        val left = (root.width * at[0] - size / 2f).toInt()
        val top = (root.height * at[1] - size / 2f).toInt()
        val current = circle.layoutParams as? FrameLayout.LayoutParams
        if (current != null && current.width == size && current.leftMargin == left && current.topMargin == top) return
        val params = FrameLayout.LayoutParams(size, size)
        params.leftMargin = left
        params.topMargin = top
        circle.layoutParams = params
    }
}
