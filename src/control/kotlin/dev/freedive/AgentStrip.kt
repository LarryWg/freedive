package dev.freedive

import android.graphics.Color
import android.graphics.Rect
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnPreDraw

internal class AgentStrip(
    private val service: ControlService,
    private val manager: WindowManager
) : AutoCloseable {
    var outside: ((MotionEvent) -> Unit)? = null
    private val ui = ControlViews(service)
    private val anchor = service.area.top + ui.dp(9)
    private val params = service.layout(minOf(service.area.width() - ui.dp(16), ui.dp(380))).apply {
        flags = flags or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        x += (service.area.width() - width) / 2
        y = anchor
    }
    private val root = object : LinearLayout(service) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                outside?.invoke(event)
                return true
            }
            return super.dispatchTouchEvent(event)
        }
    }.apply {
        id = R.id.agent_panel
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.TOP
        clipChildren = false
        background = ui.shape(service.getColor(R.color.pip_night), 30).apply {
            setStroke(ui.dp(1), 0x26FFFFFF)
        }
        elevation = ui.dp(6).toFloat()
        setPadding(ui.dp(6), ui.dp(6), ui.dp(8), ui.dp(6))
        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
    }
    private val pip = PipButton(service).apply {
        id = R.id.screen_cancel
        stopping = true
        filterTouchesWhenObscured = true
        contentDescription = service.getString(R.string.stop)
        setOnClickListener { service.showHandle() }
    }
    private val subtitle = line(12, 0xFFCFC7FF.toInt()).apply {
        id = R.id.agent_state
        maxLines = 1
    }
    private val title = line(15, Color.WHITE).apply {
        id = R.id.screen_progress
        typeface = ui.strong
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val action = button()
    private val decline = button().apply {
        id = R.id.agent_decline
        visibility = View.GONE
        background = ui.ripple(0xFF3E3C56.toInt(), 24)
    }
    var onBoundsChange: ((Rect) -> Unit)? = null

    init {
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> onBoundsChange?.invoke(bounds) }
        root.addView(pip, service.size, service.size)
        val words = ui.column().apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = service.size
            setPadding(ui.dp(8), ui.dp(3), ui.dp(5), ui.dp(3))
            addView(subtitle)
            addView(title)
        }
        root.addView(words, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val buttons = ui.column().apply {
            addView(action, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END })
            addView(decline, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.END
                topMargin = ui.dp(6)
            })
        }
        root.addView(buttons, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_VERTICAL
        })
    }

    private fun button() = line(14, Color.WHITE).apply {
        gravity = Gravity.CENTER
        typeface = ui.strong
        maxLines = 2
        filterTouchesWhenObscured = true
        minWidth = ui.dp(52)
        maxWidth = params.width / 3
        minHeight = ui.dp(48)
        setPadding(ui.dp(10), 0, ui.dp(10), 0)
    }

    private fun line(size: Int, color: Int) = TextView(service).apply {
        textSize = size.toFloat()
        typeface = ui.font
        setTextColor(color)
        includeFontPadding = false
        ellipsize = TextUtils.TruncateAt.END
    }

    val visible get() = root.isAttachedToWindow && pip.isShown && pip.width > 0 && !root.hasWindowFocus()
    val bounds get() = Rect().also { root.getGlobalVisibleRect(it) }.apply {
        val origin = IntArray(2)
        root.getLocationOnScreen(origin)
        offsetTo(origin[0], origin[1])
    }

    fun show() = manager.addView(root, params)

    fun afterPreview(run: () -> Unit) {
        root.doOnPreDraw { root.post(run) }
        root.invalidate()
    }

    // Move only between steps, and only when the controls would hide the target.
    fun reveal(target: ControlTarget? = null) {
        val box = bounds
        val gap = ui.dp(10)
        val y = when {
            target == null -> anchor
            target.right <= box.left || target.left >= box.right ||
                target.top >= box.bottom + gap || target.bottom + gap <= box.top -> return
            target.top >= anchor + box.height() + gap -> anchor
            target.bottom + gap + box.height() <= service.area.centerY() -> target.bottom + gap
            else -> anchor
        }
        if (params.y != y && root.isAttachedToWindow) {
            params.y = y
            manager.updateViewLayout(root, params)
        }
    }

    fun update(
        mood: PipMood, heading: String, text: String, button: Int = 0, approve: Boolean = false,
        finished: Boolean = false, keepStop: Boolean = false, truncated: (() -> Unit)? = null,
        refuse: Int = 0, refused: (() -> Unit)? = null, clicked: (() -> Unit)? = null
    ) {
        pip.mood = mood
        pip.stopping = !finished || keepStop
        pip.contentDescription = service.getString(if (pip.stopping) R.string.stop else R.string.close)
        subtitle.text = heading
        title.maxLines = if (approve) 12 else if (finished) 4 else 2
        title.text = text
        action.id = if (approve) R.id.screen_approve else R.id.agent_action
        action.visibility = if (button == 0) View.GONE else View.VISIBLE
        action.isEnabled = !approve && clicked != null
        action.background = ui.ripple(if (approve) service.getColor(R.color.pip_iris) else 0xFF3E3C56.toInt(), 24)
        if (button != 0) action.setText(button)
        if (approve) root.doOnPreDraw {
            if (action.id != R.id.screen_approve || title.text != text) return@doOnPreDraw
            if (title.fullyReadable() && action.fullyReadable()) action.isEnabled = clicked != null
            else root.post { if (action.id == R.id.screen_approve && visible) truncated?.invoke() }
        }
        action.setOnClickListener {
            if (!action.isEnabled || approve && !title.fullyReadable()) return@setOnClickListener
            action.isEnabled = false
            decline.isEnabled = false
            clicked?.invoke()
        }
        decline.visibility = if (refuse == 0) View.GONE else View.VISIBLE
        decline.isEnabled = refused != null
        if (refuse != 0) decline.setText(refuse)
        decline.setOnClickListener {
            if (!decline.isEnabled) return@setOnClickListener
            decline.isEnabled = false
            action.isEnabled = false
            refused?.invoke()
        }
    }

    private fun TextView.fullyReadable(): Boolean {
        val lines = layout ?: return false
        if (lines.lineCount == 0 || lines.getEllipsisCount(lines.lineCount - 1) != 0) return false
        val visible = Rect()
        return getLocalVisibleRect(visible) && visible.height() >= lines.height &&
            height - compoundPaddingTop - compoundPaddingBottom >= lines.height
    }

    override fun close() {
        if (root.parent != null) manager.removeViewImmediate(root)
    }
}
