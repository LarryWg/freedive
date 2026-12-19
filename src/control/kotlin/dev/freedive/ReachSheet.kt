package dev.freedive

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock.elapsedRealtime
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.view.isNotEmpty

// Mirrors far controls near the thumb. Each tap is rechecked against a fresh read of the app.
internal class ReachSheet(private val service: ControlService, private val manager: WindowManager) {
    private val ui = ControlViews(service)
    private val main = Handler(Looper.getMainLooper())
    private val tree get() = service.tree
    private val leftHanded = service.reachLeft
    @Volatile private var active = false
    @Volatile private var generation = 0L
    private var source: SelectionSource? = null
    private var screen: ControlScreen? = null
    private var items = emptyList<AgentItem>()
    private var busy = false
    private var clicking = false
    private var followUntil = 0L
    private var misses = 0
    private val close = Runnable { dismiss() }
    private val refreshLater = Runnable { refresh() }
    private val verifyWindow = Runnable { verifyWindow() }

    private val chips = ui.column()
    private val status = ui.label(R.string.reach_checking, 14, Color.WHITE).apply {
        id = R.id.reach_status
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val root = object : LinearLayout(service) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                // Android can report our own accessibility clicks as outside touches.
                val ownClick = clicking && event.deviceId == 0 && event.getToolType(0) == MotionEvent.TOOL_TYPE_UNKNOWN
                if (active && !ownClick && !busy) dismiss()
                return true
            }
            return super.dispatchTouchEvent(event)
        }
    }.apply {
        id = R.id.reach_sheet
        orientation = LinearLayout.VERTICAL
        background = ui.shape(0xF5262628.toInt(), 20).apply { setStroke(1, 0x42FFFFFF) }
        setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(10))
        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
    }
    private val position = service.layout().apply { flags = flags or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH }

    val choices get() = items.map { it.label }

    fun show() {
        val title = ui.label(R.string.reach_title, 15, Color.WHITE).apply {
            typeface = ui.strong
            isAccessibilityHeading = true
        }
        val stop = ui.iconButton(R.drawable.pip_stop, R.string.stop, ui.rose, Color.WHITE).apply {
            id = R.id.reach_stop
            setOnClickListener { dismiss() }
        }
        val header = LinearLayout(service).apply {
            gravity = Gravity.CENTER_VERTICAL
            val text = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            // Keep Stop on the thumb's side.
            if (leftHanded) {
                addView(stop)
                addView(title, text.apply { marginStart = ui.dp(10) })
            } else {
                addView(title, text)
                addView(stop)
            }
        }
        with(ui) {
            root.line(header, 0)
            root.line(status, 4)
            root.line(ScrollView(service).apply { addView(chips, MATCH_PARENT, WRAP_CONTENT) }, 6)
        }
        place()
        manager.addView(root, position)
        active = true
        service.watchContent(true)
        main.postDelayed(close, IDLE_MS)
        // Let Pip's panel fold before reading the app.
        main.postDelayed(refreshLater, 220)
    }

    private fun place() {
        val area = service.area
        val inset = ui.dp(8)
        position.width = minOf(area.width() - 2 * inset, ui.dp(380))
        root.measure(View.MeasureSpec.makeMeasureSpec(position.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(area.height() / 2, View.MeasureSpec.AT_MOST))
        position.height = minOf(root.measuredHeight, area.height() / 2)
        position.x = area.left + if (leftHanded) inset else area.width() - position.width - inset
        position.y = area.top + area.height() - position.height - ui.dp(12)
        if (active) manager.updateViewLayout(root, position)
    }

    private fun zone() = service.area.let { ReachZone(it.left, it.top, it.right, it.bottom, leftHanded) }

    private fun render(next: List<AgentItem>, message: String?) {
        val same = next.map { it.label to it.target.node } == items.map { it.label to it.target.node }
        items = next
        status.text = message ?: service.getString(if (next.isEmpty()) R.string.reach_empty else R.string.reach_help)
        if (same && chips.isNotEmpty()) {
            chips.forEachChip { isEnabled = true }
            return place()
        }
        chips.removeAllViews()
        for (pair in next.chunked(2)) {
            val cells = pair.map(::chip).toMutableList<View>()
            if (cells.size == 1) {
                // Line up a lone chip with the thumb.
                val spacer = View(service)
                if (leftHanded) cells.add(spacer) else cells.add(0, spacer)
            }
            with(ui) { chips.row(*cells.toTypedArray(), gap = 6) }
        }
        place()
    }

    private fun chip(item: AgentItem) = ui.button(R.string.reach_title).apply {
        id = R.id.reach_chip
        text = item.label
        contentDescription = service.getString(R.string.step_tap, item.label)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        minHeight = ui.dp(52)
        gravity = Gravity.CENTER
        setOnClickListener { choose(item.label) }
    }

    private inline fun LinearLayout.forEachChip(action: Button.() -> Unit) {
        for (i in 0 until childCount) {
            val row = getChildAt(i) as? LinearLayout ?: continue
            for (j in 0 until row.childCount) (row.getChildAt(j) as? Button)?.action()
        }
    }

    fun choose(label: String): Boolean {
        val item = items.singleOrNull { it.label == label } ?: return false
        val observed = screen ?: return false
        val origin = source ?: return false
        if (!active || busy) return false
        busy = true
        main.removeCallbacks(refreshLater)
        main.removeCallbacks(close)
        main.postDelayed(close, IDLE_MS)
        chips.forEachChip { isEnabled = false }
        status.text = service.getString(R.string.reach_tapping, item.label)
        val job = ++generation
        val step = ControlStep.Tap(item.label)
        service.fly(item.target, step) {
            if (!active || job != generation) return@fly
            clicking = true
            service.reads.execute {
                val running = { active && job == generation }
                val fresh = tree.agentSnapshot(origin, running)
                val check = observed.reachCheck(fresh, item.target)
                val sent = check == ReachCheck.TAP &&
                    tree.agentPerform(origin, item.target, step, observed, running) == AgentDispatch.Sent
                main.post { if (active && job == generation) tapped(item, check, sent) }
            }
        }
        return true
    }

    private fun tapped(item: AgentItem, check: ReachCheck, sent: Boolean) {
        busy = false
        if (check == ReachCheck.CLOSE) return dismiss()
        if (!sent) {
            clicking = false
            service.clearCursor()
            return refresh(service.getString(R.string.reach_changed))
        }
        followUntil = elapsedRealtime() + 1_500
        status.text = service.getString(R.string.reach_tapped, item.label)
        main.postDelayed({
            clicking = false
            service.clearCursor()
            refresh(service.getString(R.string.reach_tapped, item.label))
        }, 450)
    }

    private fun refresh(message: String? = null) {
        if (!active || busy) return
        main.removeCallbacks(refreshLater)
        val expected = source
        val follow = elapsedRealtime() < followUntil
        val job = ++generation
        service.reads.execute {
            if (!active || job != generation) return@execute
            val current = tree.selectionSource()
            val fresh = current?.let { tree.agentSnapshot(it) { active && job == generation } }
            main.post {
                if (!active || job != generation || busy) return@post
                val moved = expected != null && current != expected &&
                    !(follow && current?.packageName == expected.packageName)
                if (current == null || moved || service.keyboardVisible()) {
                    if (expected == null) Toast.makeText(service, R.string.screen_unavailable, Toast.LENGTH_SHORT).show()
                    return@post dismiss()
                }
                if (fresh == null) {
                    // A changing list can interrupt a read. Try a few times before giving up.
                    if (++misses > 3) return@post dismiss()
                    main.postDelayed(refreshLater, 300)
                    return@post
                }
                misses = 0
                source = current
                screen = fresh
                render(fresh.reachItems(zone(), ui.dp(24)), message)
            }
        }
    }

    fun contentChanged(windowId: Int) {
        if (!active || busy || windowId != source?.windowId || main.hasCallbacks(refreshLater)) return
        main.postDelayed(refreshLater, 500)
    }

    fun checkWindow() {
        if (!active || main.hasCallbacks(verifyWindow)) return
        main.postDelayed(verifyWindow, 150)
    }

    private fun verifyWindow() {
        val expected = source ?: return
        if (!active || busy) return
        val current = tree.selectionSource()
        when {
            current == expected -> Unit
            current != null && elapsedRealtime() < followUntil && current.packageName == expected.packageName ->
                refresh()
            else -> dismiss()
        }
    }

    private fun dismiss() {
        service.showHandle()
    }

    fun close() {
        active = false
        generation++
        main.removeCallbacksAndMessages(null)
        service.watchContent(false)
        if (root.parent != null) manager.removeViewImmediate(root)
    }

    private companion object {
        const val IDLE_MS = 20_000L
    }
}
