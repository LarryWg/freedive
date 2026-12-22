package dev.freedive

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedDispatcher

// A separate app that reports the gesture it actually received.
class GestureTargetActivity : Activity() {
    private var status: TextView? = null
    private var startX = 0f
    private var startY = 0f

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            fitsSystemWindows = true
            gravity = Gravity.CENTER
        }
        val stateLabel = object : TextView(this) {
            var rows: AccessibilityNodeProvider? = null
            override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? = rows
        }.apply { text = "Ready" }
        status = stateLabel
        val source = object : TextView(this) {
            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                super.onInitializeAccessibilityNodeInfo(info)
                if (Build.VERSION.SDK_INT >= 32) info?.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DRAG_START)
            }

            override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                if (Build.VERSION.SDK_INT >= 32 && action == AccessibilityNodeInfo.AccessibilityAction.ACTION_DRAG_START.id) {
                    return startDragAndDrop(ClipData.newPlainText("label", text), DragShadowBuilder(this),
                        null, View.DRAG_FLAG_ACCESSIBILITY_ACTION)
                }
                return super.performAccessibilityAction(action, arguments)
            }
        }.apply { text = "Draft" }
        val quiet = intent.hasExtra("quiet")
        val destination = (if (quiet) object : CheckBox(this) {
            // Accept the tap without changing state.
            override fun toggle() = Unit
        } else TextView(this)).apply {
            text = "Folder"
            setOnLongClickListener {
                status?.text = "Held"
                true
            }
            setOnDragListener { _, event ->
                if (event.action == DragEvent.ACTION_DROP) status?.text = "Moved"
                true
            }
        }
        if (intent.hasExtra("row")) {
            stateLabel.text = intent.getStringExtra("row")
            stateLabel.setOnClickListener { source.text = "Opened" }
        } else if (intent.hasExtra("slowBack")) {
            stateLabel.rows = ChangingList(stateLabel, true, this)
            if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT) { stateLabel.text = "Refreshing" }
        } else if (intent.hasExtra("persistent")) {
            stateLabel.rows = ChangingList(stateLabel, intent.getBooleanExtra("persistent", false), null)
            source.text = "Refresh"
            source.setOnClickListener { stateLabel.text = "Refreshing" }
            destination.text = "Open"
            destination.setOnClickListener { stateLabel.text = "Opened" }
        } else if (quiet) {
            source.text = "Details"
            source.setOnClickListener {}
            destination.text = "Captions"
        }
        for (row in arrayOf(source, stateLabel, destination)) {
            row.gravity = Gravity.CENTER
            page.addView(row, LinearLayout.LayoutParams(0, (60 * resources.displayMetrics.density).toInt(), 1f))
        }
        setContentView(page)
    }

    override fun onNewIntent(intent: Intent?) {
        if (intent == null) return
        super.onNewIntent(intent)
        if (intent.hasExtra("row")) status?.text = intent.getStringExtra("row")
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (intent.hasExtra("slowBack")) status?.text = "Refreshing" else super.onBackPressed()
    }

    private class ChangingList(
        private val target: TextView?, private val persistent: Boolean, private val closing: Activity?
    ) : AccessibilityNodeProvider() {
        // Keep the missing row beyond Android's automatic prefetch batch.
        private val lastRow = 64

        override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
            val host = target ?: return null
            if (id == HOST_VIEW_ID) return AccessibilityNodeInfo().apply {
                setSource(host)
                host.onInitializeAccessibilityNodeInfo(this)
                if ("Refreshing".equals(host.text)) for (row in 1..lastRow) addChild(host, row)
            }
            if (id == lastRow && closing != null) {
                // Let Back finish while the accessibility read is still blocked.
                closing.finish()
                SystemClock.sleep(250)
            }
            if (id == lastRow && !persistent) host.text = "Refreshed"
            if (id !in 1 until lastRow) return null
            return AccessibilityNodeInfo().apply {
                setSource(host, id)
                setParent(host)
                packageName = host.context.packageName
                className = View::class.java.name
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean {
        if (event == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
            }
            MotionEvent.ACTION_UP -> {
                val row = Rect()
                status?.getGlobalVisibleRect(row)
                status?.text = when {
                    event.x - startX > 16 && row.contains(startX.toInt(), startY.toInt()) &&
                        row.contains(event.x.toInt(), event.y.toInt()) -> "Across"
                    event.x - startX > 50 -> "Right"
                    startX - event.x > 50 -> "Left"
                    event.y - startY > 50 -> "Down"
                    startY - event.y > 50 -> "Up"
                    else -> "Tap"
                }
            }
        }
        return true
    }
}
