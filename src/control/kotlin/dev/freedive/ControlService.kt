package dev.freedive

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

class ControlService : AccessibilityService() {
    companion object {
        private var connection = WeakReference<ControlService>(null)
        internal val connected get() = connection.get()
    }

    private val manager by lazy { getSystemService(WindowManager::class.java) }
    private val ui by lazy { ControlViews(this) }
    internal val reads = Executors.newSingleThreadExecutor()
    internal val requests = Executors.newSingleThreadExecutor()
    internal val tree by lazy { ControlTree(this) }
    private var handle: PipButton? = null
    private var panel: ControlPanel? = null
    private var agent: AgentRun? = null
    internal var child: ChildGuard? = null
        private set
    internal val childRunActive get() = agent != null || panel != null
    private val main = Handler(Looper.getMainLooper())
    private data class VoiceSequence(
        val model: ModelSession, val access: ScreenAccess, val voice: LocalVoice, val flow: FollowUpVoice
    )
    private var voiceSequence: VoiceSequence? = null
    private var voiceResume: Runnable? = null
    private var voiceDeadline: Runnable? = null
    private var horizontal = 0.985f
    private var vertical = 0.66f
    private var lastTip: PointF? = null
    private val pointer by lazy { PipCursor(this) }
    private var livePointWindow: Int? = null
    internal var area = Rect()
        private set

    private fun safeArea() = manager.currentWindowMetrics.let { metrics ->
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        metrics.bounds.apply { inset(bars) }
    }

    // Raw touch and node coordinates start at the physical left edge.
    internal val horizontalGravity = Gravity.getAbsoluteGravity(Gravity.START, View.LAYOUT_DIRECTION_LTR)
    internal val size get() = ui.dp(48)
    internal val anchorX get() = ((area.width() - size).coerceAtLeast(0) * horizontal).toInt()
    internal val anchorY get() = ((area.height() - size).coerceAtLeast(0) * vertical).toInt()

    internal val showing get() = handle != null || panel != null
    private val lock = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = hide()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (connected === this) return
        connection = WeakReference(this)
        registerReceiver(lock, IntentFilter(Intent.ACTION_SCREEN_OFF))
        if (ChildPrefs(this).active) startChildMode(launch = false)
    }

    internal fun startChildMode(launch: Boolean = true): Boolean {
        if (connected !== this) return false
        hide()
        child?.close(finished = false)
        child = ChildGuard(this, manager).also { it.start(launch) }
        showHandle()
        return true
    }

    internal fun endChildMode() {
        val guard = child ?: return
        child = null
        ChildPrefs(this).finish()
        guard.close(finished = true)
        hide()
        watchContent(false)
        showHandle()
    }

    internal fun childHandle() {
        if (handle == null && panel == null && agent == null) showHandle()
    }

    internal fun stopChildRun() {
        if (agent != null || panel != null) collapse()
    }

    internal fun layout(width: Int = LayoutParams.WRAP_CONTENT) = LayoutParams(
        width, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or
            LayoutParams.FLAG_SECURE or LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply {
        // Android 12 can ignore system bar insets for accessibility overlays.
        fitInsetsTypes = 0
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        gravity = Gravity.TOP or horizontalGravity
        x = area.left
        y = area.top
        if (Build.VERSION.SDK_INT >= 34) setCanPlayMoveAnimation(false)
    }

    private fun handlePosition() = layout(size).apply {
        height = size
        x += anchorX
        y += anchorY
    }

    internal fun showHandle(): Boolean {
        LiveCallService.stop()
        endVoiceFollowUp()
        collapse()
        if (connected !== this || getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            hide()
            return false
        }
        if (handle != null) return true
        area = safeArea()
        val button = PipButton(this).apply {
            id = R.id.control_handle
            locked = child != null
            contentDescription = getString(if (locked) R.string.child_handle else R.string.control_open_panel)
            move = { dx, dy ->
                horizontal = (horizontal + dx.toFloat() / (area.width() - size).coerceAtLeast(1)).coerceIn(0f, 1f)
                vertical = (vertical + dy.toFloat() / (area.height() - size).coerceAtLeast(1)).coerceIn(0f, 1f)
                manager.updateViewLayout(this, handlePosition())
            }
            setOnClickListener { open() }
        }
        return try {
            manager.addView(button, handlePosition())
            handle = button
            true
        } catch (_: RuntimeException) {
            hide()
            false
        }
    }

    internal fun startGoal(text: String): Boolean {
        if (!showHandle()) return false
        val model = ModelSession.current
        if (model != null) return beginAgent(text, model, null)
        return startPanel(text)
    }

    internal fun startListening() = showHandle() && startPanel(null)

    private fun startPanel(text: String?): Boolean {
        val button = handle ?: return false
        // The launcher moves behind the target app after dispatch.
        return button.postDelayed({
            if (handle === button && panel == null && agent == null && button.isShown) {
                open(initialGoal = text, listen = text == null)
            }
        }, 380L)
    }

    internal fun beginAgent(
        text: String, model: ModelSession, originWindow: Int?, listening: ListeningState? = null,
        previous: PreviousExchange? = null, call: LiveConversation.Delegation? = null,
        voiceSource: SelectionSource? = null
    ): Boolean {
        if (connected !== this || handle == null || model !== ModelSession.current) return false
        // A child's words reach only the model and screen access the parent approved.
        if (child?.permits(model) == false) return false
        if ((previous != null || call != null) && (originWindow == null || !sameWindow(originWindow))) return false
        if (call == null && LiveCallService.active) return false
        val kept = voiceSource != null && listening == null && voiceSequence?.let {
            it.model === model && validVoiceSequence(it) && it.flow.submit()
        } == true
        if (!kept) {
            endVoiceFollowUp()
            if (voiceSource != null) return false
        }
        val strip = panel?.agentStrip
        collapse()
        return try {
            handle?.visibility = View.GONE
            val run = AgentRun(this, manager, model, text.trim(), originWindow, listening, strip, previous, call, voiceSource)
            agent = run
            run.start()
            true
        } catch (_: RuntimeException) {
            endVoiceFollowUp()
            collapse()
            false
        }
    }

    internal fun open(voice: LocalVoice = LocalVoice(this), initialGoal: String? = null, listen: Boolean = false) {
        if (agent != null) return
        child?.let { if (!it.canTalk) return it.unlock() }
        openPanel(voice, initialGoal, listen)
    }

    private fun openPanel(
        voice: LocalVoice, initialGoal: String?, listen: Boolean, resumeAt: SelectionSource? = null
    ) {
        if (handle == null || panel != null) return
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return hide()
        try {
            handle?.visibility = View.GONE
            val current = ControlPanel(this, manager, voice)
            panel = current
            current.show(initialGoal, listen, resumeAt)
        } catch (_: RuntimeException) {
            hide()
        }
    }

    private fun validVoiceSequence(sequence: VoiceSequence) =
        sequence.flow.live && connected === this && followUpVoiceEnabled && !LiveCallService.active &&
            ModelSession.current === sequence.model && sequence.model.access == sequence.access &&
            !sequence.model.config.isRealtime && sequence.model.config.isValid &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            getSystemService(PowerManager::class.java).isInteractive &&
            !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    internal fun startVoiceFollowUp(model: ModelSession, voice: LocalVoice): Boolean {
        endVoiceFollowUp()
        val sequence = VoiceSequence(model, model.access, voice, FollowUpVoice(SystemClock::elapsedRealtime))
        if (!validVoiceSequence(sequence)) return false
        voiceSequence = sequence
        val deadline = Runnable { if (voiceSequence === sequence) showHandle() }
        voiceDeadline = deadline
        main.postDelayed(deadline, FollowUpVoice.LIMIT_MS)
        return true
    }

    internal fun voiceWindowMatches(source: SelectionSource) =
        tree.activeWindowId() == source.windowId && !keyboardVisible()

    internal fun canResumeVoice(model: ModelSession, source: SelectionSource) =
        voiceSequence?.let {
            it.model === model && validVoiceSequence(it) && it.flow.listening && voiceWindowMatches(source)
        } == true

    internal fun turnOffVoiceFollowUp() {
        if (voiceSequence != null) showHandle()
    }

    internal fun endVoiceFollowUp() {
        voiceSequence?.flow?.stop()
        voiceSequence = null
        voiceResume?.let(main::removeCallbacks)
        voiceResume = null
        voiceDeadline?.let(main::removeCallbacks)
        voiceDeadline = null
    }

    internal fun queueVoiceFollowUp(run: AgentRun, source: SelectionSource, keepAnswer: Boolean = false): Boolean {
        val sequence = voiceSequence ?: return false
        if (agent !== run || !validVoiceSequence(sequence) || !sequence.flow.complete()) return false
        val resume = Runnable {
            voiceResume = null
            if (voiceSequence !== sequence || agent !== run) return@Runnable
            if (!validVoiceSequence(sequence) || !voiceWindowMatches(source) || !sequence.flow.resume()) {
                showHandle()
                return@Runnable
            }
            // Keep a displayed answer readable while the next listening pill is open.
            if (!keepAnswer) collapse()
            openPanel(sequence.voice, null, listen = false, resumeAt = source)
        }
        voiceResume = resume
        main.postDelayed(resume, if (keepAnswer) 500L else 1_500L)
        return true
    }

    // Pip and the keyboard can temporarily hold focus above the same app.
    internal fun sameWindow(id: Int): Boolean = try {
        withWindows { windows ->
            windows.any { it.id == id && it.displayId == Display.DEFAULT_DISPLAY &&
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION && !it.isInPictureInPictureMode } &&
                windows.none {
                    it.id != id && (it.isActive || it.isFocused) &&
                        it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                        it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD
                }
        }
    } catch (_: RuntimeException) {
        false
    }

    internal fun keyboardVisible(onFailure: Boolean = true): Boolean = try {
        // The IME window can still cover controls during its exit animation.
        manager.currentWindowMetrics.windowInsets.isVisible(WindowInsets.Type.ime()) || withWindows { windows ->
            windows.any {
                it.displayId == Display.DEFAULT_DISPLAY && it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
            }
        }
    } catch (_: RuntimeException) {
        onFailure
    }

    internal fun pointAtIcon(icon: ControlTarget, arrived: () -> Unit) {
        val tip = PointF((icon.left + icon.right) / 2f - area.left, icon.top + (icon.bottom - icon.top) * .28f - area.top)
        flyTo(tip, null, true, tip.y >= ui.dp(40), arrived)
    }

    internal fun fly(target: ControlTarget, step: ControlStep, drop: ControlTarget? = null, arrived: () -> Unit) {
        val bounds = area
        val tip = PointF((target.left + target.right) / 2f, (target.top + target.bottom) / 2f)
        val above = target.top - bounds.top >= ui.dp(40)
        // Point just inside the edge so the cursor leaves the control's label readable.
        if (step is ControlStep.Point) {
            val inset = minOf(ui.dp(14).toFloat(), (target.bottom - target.top) / 4f)
            tip.y = if (above) target.top + inset else target.bottom - inset
        }
        if (step is ControlStep.TapAt) tip.set(step.x.toFloat(), step.y.toFloat())
        tip.offset(-bounds.left.toFloat(), -bounds.top.toFloat())
        val swipe = if (drop != null) {
            PointF((drop.left + drop.right - target.left - target.right) / 2f,
                (drop.top + drop.bottom - target.top - target.bottom) / 2f)
        } else if (step is ControlStep.Scroll) {
            val dx = (target.right - target.left) * 0.36f
            val dy = (target.bottom - target.top) * 0.36f
            when (step.direction) {
                ScrollDirection.DOWN -> PointF(0f, -dy)
                ScrollDirection.UP -> PointF(0f, dy)
                ScrollDirection.RIGHT -> PointF(-dx, 0f)
                ScrollDirection.LEFT -> PointF(dx, 0f)
            }.also { tip.offset(-it.x / 2, -it.y / 2) }
        } else null
        flyTo(tip, swipe, step is ControlStep.Point, above, arrived)
    }

    internal fun flySwipe(start: PointF, end: PointF, arrived: () -> Unit) {
        val tip = PointF(start.x - area.left, start.y - area.top)
        flyTo(tip, PointF(end.x - start.x, end.y - start.y), false, true, arrived)
    }

    private fun flyTo(tip: PointF, swipe: PointF?, indicate: Boolean, above: Boolean, arrived: () -> Unit) {
        val from = lastTip ?: PointF(anchorX + size / 2f, anchorY + size / 2f)
        val bounds = area
        if (pointer.parent == null) {
            val params = layout(bounds.width()).apply {
                height = bounds.height()
                flags = flags or LayoutParams.FLAG_NOT_TOUCHABLE
            }
            try {
                manager.addView(pointer, params)
            } catch (_: RuntimeException) {
                return collapse()
            }
        }
        pointer.fly(from, tip, swipe, indicate, above) {
            lastTip = PointF(tip.x + (swipe?.x ?: 0f), tip.y + (swipe?.y ?: 0f))
            arrived()
        }
    }

    internal fun clearCursor() {
        livePointWindow = null
        pointer.clear()
        if (pointer.parent != null) manager.removeViewImmediate(pointer)
    }

    internal fun liveStrip(pointWindow: Int? = null): AgentStrip {
        collapse(pointWindow)
        check(connected === this && handle != null)
        handle?.visibility = View.GONE
        return AgentStrip(this, manager).apply { show() }
    }

    internal fun collapse(pointWindow: Int? = null) {
        val run = agent
        agent = null
        run?.close()
        // A verified point can outlive its task while the call listens again.
        if (pointWindow != null && pointer.isShown && sameWindow(pointWindow)) {
            livePointWindow = pointWindow
        } else clearCursor()
        val active = panel
        panel = null
        active?.close()
        handle?.visibility = View.VISIBLE
    }

    internal fun hide() {
        LiveCallService.stop()
        endVoiceFollowUp()
        collapse()
        handle?.let { if (it.parent != null) manager.removeViewImmediate(it) }
        handle = null
        lastTip = null
    }

    // Receive in-app changes only while a user-initiated run has screen access.
    internal fun watchContent(enabled: Boolean) {
        val info = serviceInfo ?: return
        val content = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED or
            AccessibilityEvent.TYPE_VIEW_SELECTED or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        val types = if (enabled || child != null) info.eventTypes or content else info.eventTypes and content.inv()
        if (types == info.eventTypes) return
        info.eventTypes = types
        info.notificationTimeout = if (enabled || child != null) 24L else 60L
        serviceInfo = info
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val window = event == null || event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (window) {
            livePointWindow?.let { if (!pointer.isShown || !sameWindow(it)) clearCursor() }
            panel?.checkWindow()
            agent?.checkWindow()
            child?.windowChanged()
        }
        if (event == null || event.packageName == packageName) return
        if (!window) child?.contentChanged()
        // setText can replace a field with only a content change event.
        val edited = event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT != 0 &&
            event.className?.let { it.contains("EditText") || it.endsWith("AutoCompleteTextView") } == true
        panel?.contentChanged(event.windowId, edited)
        agent?.screenChanged(event.windowId, window, edited)
    }

    override fun onInterrupt() = hide()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!showing) return
        if (LiveCallService.active) {
            val bounds = safeArea()
            if (bounds == area) return
            area = bounds
            lastTip = null
            try {
                handle?.let { manager.updateViewLayout(it, handlePosition()) }
                LiveCallService.displayChanged()
            } catch (_: RuntimeException) {
                hide()
            }
            return
        }
        hide()
        showHandle()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    private fun disconnect() {
        child?.close(finished = false)
        child = null
        hide()
        if (connected === this) {
            connection.clear()
            unregisterReceiver(lock)
        }
    }

    override fun onDestroy() {
        disconnect()
        reads.shutdownNow()
        requests.shutdownNow()
        super.onDestroy()
    }
}
