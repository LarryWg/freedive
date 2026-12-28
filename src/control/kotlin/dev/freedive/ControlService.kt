package dev.freedive

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.animation.ValueAnimator
import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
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
    internal val captureInterval = CaptureInterval()
    internal val requests = Executors.newSingleThreadExecutor()
    internal val tree by lazy {
        ControlTree(this) { source ->
            agent?.windowProtected(source)
            panel?.windowProtected(source)
        }
    }
    private var handle: PipButton? = null
    private var composer: PipComposer? = null
    private var avoid = emptyList<Rect>()
    internal val typing get() = composer?.editing == true
    internal val composerBounds get() = composer?.bounds
    internal val taskInput get() = agent != null || LiveCallService.active
    private var panel: ControlPanel? = null
    private var agent: ActiveTask? = null
    @Volatile internal var background: PipDisplay? = null
        private set
    internal var chatVisible = false
        set(value) {
            if (field == value) return
            field = value
            syncHandleVisibility()
            if (!value) panelStart?.let {
                main.removeCallbacks(it)
                main.post(it)
            }
            if (agent == null) {
                if (value) dismissComposer() else main.post(offerInput)
            }
            if (background != null) {
                (agent as? PipRun)?.showInChat(value)
                background?.update()
            }
        }
    internal val workDisplay get() = background?.let { it.displayId ?: Display.INVALID_DISPLAY } ?: Display.DEFAULT_DISPLAY

    internal fun refreshAppearance() {
        if (showing && agent == null && panel == null) {
            hide()
            showHandle()
        }
    }
    private val main = Handler(Looper.getMainLooper())
    private var panelStart: Runnable? = null
    private var voiceSequence: VoiceSequence? = null
    internal val voiceStatus get() = voiceSequence?.voiceStatus
    internal val checkingVoiceDestination get() = voiceSequence?.let { it.watchEdits && it.changedApp } == true
    internal val interruptionStatus get() = agent?.interruptionStatus ?: ExchangeStatus.INTERRUPTED
    internal val interruptedArrival get() = agent?.takeIf { it.interruptionStatus == ExchangeStatus.INTERRUPTED }?.verifiedArrival
    private var voiceResume: Runnable? = null
    private var voiceDeadline: Runnable? = null
    private var horizontal = 0.985f
    private var vertical = 0.10f
    private var tucked = false
    private var lastTip: PointF? = null
    private var pointer: PipCursor? = null
    private var livePointWindow: Int? = null
    private val overlayConfig = Configuration()
    internal var area = Rect()
        private set

    private fun safeArea() = manager.currentWindowMetrics.let { metrics ->
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        // Android 12 can share this rectangle with other windows.
        Rect(metrics.bounds).apply { inset(bars) }
    }

    // Raw touch and node coordinates start at the physical left edge.
    internal val horizontalGravity = Gravity.getAbsoluteGravity(Gravity.START, View.LAYOUT_DIRECTION_LTR)
    internal val size get() = ui.dp(48)
    internal val anchorX get() = ((area.width() - size).coerceAtLeast(0) * horizontal).toInt()
    internal val anchorY get() = ((area.height() - size).coerceAtLeast(0) * vertical).toInt()

    // The idle, task and reply windows share the same anchor as the command panel.
    internal fun barFrame(compact: Boolean = false, belowHandle: Boolean = false): Rect {
        val gap = minOf(ui.dp(8), area.width() / 4)
        val preferred = if (compact) ui.dp(if (ui.compact) 174 else 142) else ui.dp(320)
        val reserved = if (belowHandle) 0 else size + gap
        val width = minOf(preferred, (area.width() - reserved - 2 * gap).coerceAtLeast(1))
        val before = anchorX - width - gap
        val after = anchorX + size + gap
        val left = area.left + when {
            before >= gap -> before
            after + width + gap <= area.width() -> after
            else -> (anchorX + (size - width) / 2).coerceIn(gap, area.width() - width - gap)
        }
        var top = area.top + anchorY
        if (compact && before < gap && after + width + gap > area.width()) {
            top += if (top + size * 2 + gap <= area.bottom) size + gap else -size - gap
            top = top.coerceAtLeast(area.top)
        }
        return Rect(left, top, left + width, top + size)
    }

    internal val showing get() = handle != null || panel != null
    internal val idle get() = handle != null && panel == null && agent == null && !typing &&
        panelStart == null && voiceSequence == null && !LiveCallService.active
    private val lock = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = hide()
    }

    @RequiresApi(33)
    override fun onCreateInputMethod(): InputMethod = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            if (background == null) agent?.editorStarted()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (connected === this) return
        connection = WeakReference(this)
        ChatTasks.onConnectionChanged()
        registerReceiver(lock, IntentFilter(Intent.ACTION_SCREEN_OFF))
    }

    internal fun layout(width: Int = LayoutParams.WRAP_CONTENT) = LayoutParams(
        width, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or
            LayoutParams.FLAG_HARDWARE_ACCELERATED,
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

    private val hideIdleHandle get() = chatVisible || PipSettingsPage.visible && idle && composer?.followUp == null

    private fun syncHandleVisibility() {
        val button = handle ?: return
        val visible = if (hideIdleHandle) View.INVISIBLE else View.VISIBLE
        if (button.visibility == visible) return
        button.visibility = visible
        positionHandle()
    }

    private fun handlePosition() = layout(size).apply {
        if (hideIdleHandle) {
            flags = flags or LayoutParams.FLAG_NOT_TOUCHABLE
            alpha = 0f
        }
        height = size
        x += anchorX
        val limit = minOf(composer?.bottomLimit ?: area.bottom, panel?.bottomLimit ?: area.bottom)
        y = minOf(y + anchorY, limit - size)
        val occupied = listOfNotNull(composerBounds) + avoid
        if (occupied.any { Rect.intersects(it, Rect(x, y, x + size, y + size)) }) {
            val margin = ui.dp(6)
            val left = area.left + margin
            val right = area.right - size - margin
            val top = area.top + margin
            val bottom = limit - size - margin
            // Stay next to the expanded bar, even if it overlaps the drag anchor.
            fun fits(px: Int, py: Int): Boolean {
                val candidate = Rect(px, py, px + size, py + size)
                return area.contains(candidate) && candidate.bottom <= limit &&
                    occupied.none { Rect.intersects(it, candidate) }
            }
            val adjacent = composerBounds?.top?.takeIf { fits(x, it) }
                ?: occupied.flatMap { listOf(it.top - size - margin, it.bottom + margin) }
                    .filter { fits(x, it) }.minByOrNull { kotlin.math.abs(it - y) }
            if (adjacent != null) y = adjacent
            else for ((px, py) in listOf(right to top, left to top, right to bottom, left to bottom)) {
                if (!fits(px, py)) continue
                x = px
                y = py
                break
            }
        }
    }

    internal fun leaveVisible(rectangles: List<Rect>) {
        if (avoid == rectangles) return
        avoid = rectangles.map(::Rect)
        positionHandle()
    }

    internal fun positionHandle() {
        handle?.takeIf { it.isAttachedToWindow }?.let { manager.updateViewLayout(it, handlePosition()) }
    }

    internal fun onHandle(event: MotionEvent): Boolean {
        if (composerBounds?.contains(event.rawX.toInt(), event.rawY.toInt()) == true) return true
        val button = handle?.takeIf { it.isShown && !chatVisible } ?: return false
        val origin = IntArray(2)
        button.getLocationOnScreen(origin)
        return event.rawX.toInt() - origin[0] in 0 until button.width &&
            event.rawY.toInt() - origin[1] in 0 until button.height
    }

    internal fun express(mood: PipMood) {
        handle?.mood = mood
        handle?.stateDescription = if (mood == PipMood.THINKING) getString(R.string.agent_thinking) else null
    }

    internal fun voiceLevel(rmsDb: Float) {
        handle?.takeIf { it.mood == PipMood.LISTENING }?.level = (rmsDb + 2f) / 12f
    }

    internal fun interact() {
        if (tucked && idle) {
            tucked = false
            positionInput(null)
            return
        }
        if (typing) return cancelDraft()
        if (composer?.followUp != null) return checkNotNull(composer).edit()
        if (panel != null) {
            showHandle()
            return
        }
        if (agent == null && !LiveCallService.active) return open()
        if (LiveCallService.active) {
            val previous = replacementContext()
            LiveCallService.stop()
            input(previous)
        }
        if (composerBounds?.isEmpty != false && !positionInput(null)) return
        composer?.edit()
    }

    // A resting field cannot take focus, change sharing or authorize a step.
    private fun input(previous: PreviousExchange? = null): PipComposer? {
        val model = ModelSession.current
        if (handle == null) return null
        composer?.let { if (it.model === model) return it }
        dismissComposer()
        return PipComposer(this, manager, model, {
            if (LiveCallService.active) {
                val context = replacementContext()
                LiveCallService.stop()
                input(context)
                if (positionInput(null)) composer?.edit()
            } else if (!retireAnswerMic() && background == null) {
                if (panel != null) collapse(keepInput = true) else agent?.prepareToType()
            }
        }) { message ->
            val context = previous ?: if (agent != null) replacementContext() else null
            startGoal(message, context)
        }.also { composer = it }
    }

    private val offerInput = Runnable {
        if (!tucked && idle && !chatVisible && !PipSettingsPage.visible && composer == null) positionInput(null)
    }

    internal fun refreshIdleInput() {
        if (!idle) return
        syncHandleVisibility()
        if (PipSettingsPage.visible) {
            if (composer?.followUp == null) dismissComposer()
        } else main.post(offerInput)
    }

    internal fun positionInput(slot: Rect?): Boolean {
        val editor = input() ?: return false
        return try {
            val compact = slot == null && idle && editor.followUp == null
            editor.place(slot ?: barFrame(compact), compact)
            true
        } catch (_: RuntimeException) {
            dismissComposer()
            false
        }
    }

    internal fun showReplyComposer(compose: Boolean, onFollowUp: (String) -> Boolean): Boolean {
        if (!positionInput(barFrame())) return false
        val editor = composer ?: return false
        editor.followUp = onFollowUp
        if (compose) editor.edit()
        return true
    }

    internal fun dismissReplyComposer() {
        composer?.followUp = null
    }

    internal fun cancelDraft() {
        composer?.reset()
        if (idle) positionInput(null)
        (agent as? PipRun)?.composerClosed()
    }

    internal fun dismissComposer() {
        val current = composer ?: return
        composer = null
        current.close()
    }

    internal fun replacementContext() = ChatTasks.interruptContext(interruptionStatus) ?: ChatTasks.phoneContext()

    internal fun clearTurn(pointWindow: Int? = null) {
        // Reattaching a resting bar can briefly offset Android's coordinates for the app below.
        val keep = composer?.takeIf { !it.editing && it.model === ModelSession.current &&
            !chatVisible && !PipSettingsPage.visible }
        keep?.followUp = null
        collapse(pointWindow, keepInput = keep != null)
    }

    internal fun showHandle(): Boolean {
        tucked = false
        if (agent != null) PipTiming.mark("dismiss_start")
        LiveCallService.stop()
        endVoiceFollowUp()
        clearTurn()
        if (composer != null) positionInput(null)
        PipTiming.mark("dismiss_end")
        if (connected !== this || getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            hide()
            return false
        }
        main.post(offerInput)
        if (handle != null) return true
        area = safeArea()
        overlayConfig.setTo(resources.configuration)
        val button = PipButton(this).apply {
            id = R.id.control_handle
            if (chatVisible) visibility = View.INVISIBLE
            contentDescription = getString(R.string.control_open_panel)
            move = { dx, dy ->
                horizontal = (horizontal + dx.toFloat() / (area.width() - size).coerceAtLeast(1)).coerceIn(0f, 1f)
                vertical = (vertical + dy.toFloat() / (area.height() - size).coerceAtLeast(1)).coerceIn(0f, 1f)
                if (agent == null && !LiveCallService.active) {
                    if (composer != null) positionInput(null)
                    panel?.place()
                }
                manager.updateViewLayout(this, handlePosition())
            }
            fun direction(label: Int, dx: Int, dy: Int) {
                ViewCompat.addAccessibilityAction(this, getString(label)) { _, _ ->
                    if (handle !== this || !isShown) return@addAccessibilityAction false
                    val x = anchorX
                    val y = anchorY
                    move(dx, dy)
                    x != anchorX || y != anchorY
                }
            }
            direction(R.string.control_move_left, -size, 0)
            direction(R.string.control_move_right, size, 0)
            direction(R.string.control_move_up, 0, -size)
            direction(R.string.control_move_down, 0, size)
            filterTouchesWhenObscured = true
            setOnClickListener { interact() }
            setOnLongClickListener {
                if (!idle || chatVisible || PipSettingsPage.visible || composer?.followUp != null) {
                    return@setOnLongClickListener false
                }
                tucked = !tucked
                if (tucked) dismissComposer() else positionInput(null)
                true
            }
            ViewCompat.replaceAccessibilityAction(this, AccessibilityActionCompat.ACTION_LONG_CLICK,
                getString(R.string.control_toggle_bar)) { view, _ -> view.performLongClick() }
        }
        return try {
            manager.addView(button, handlePosition())
            handle = button
            syncHandleVisibility()
            true
        } catch (_: RuntimeException) {
            hide()
            false
        }
    }

    internal fun startGoal(text: String, previous: PreviousExchange? = null): Boolean {
        if (!showHandle()) return false
        val model = ModelSession.current
        if (model != null) return beginAgent(text, model, null, previous = previous, fromChat = true)
        if (pipWorkspace == PipWorkspace.BACKGROUND) return false
        return startPanel(text)
    }

    internal fun startListening(voice: LocalVoice = LocalVoice(this)) = showHandle() && startPanel(null, voice)

    private fun startPanel(text: String?, voice: LocalVoice = LocalVoice(this)): Boolean {
        val button = handle ?: return false
        val owner = ModelSession.current
        val start = Runnable {
            panelStart = null
            if (!chatVisible && handle === button && panel == null && agent == null && button.isShown &&
                ModelSession.current === owner) {
                open(voice, initialGoal = text, listen = text == null)
            }
        }
        panelStart = start
        // onStop releases the handoff. Expire it if the launcher never leaves.
        return main.postDelayed(start, if (chatVisible) 2500L else 380L)
    }

    internal fun beginAgent(
        text: String, model: ModelSession, originWindow: Int?, listening: ListeningState? = null,
        previous: PreviousExchange? = null, call: LiveConversation.Delegation? = null,
        voiceSource: SelectionSource? = null, viewer: ViewerRead? = null, attached: SelectionSource? = null,
        fromChat: Boolean = false, spoken: Boolean = voiceSource != null || call != null
    ): Boolean {
        if (connected !== this || handle == null || model !== ModelSession.current) return false
        if ((previous != null && !fromChat || call != null || viewer != null) &&
            (originWindow == null || !sameWindow(originWindow))) return false
        if (call == null && LiveCallService.active) return false
        val sequence = voiceSequence?.takeIf {
            voiceSource != null && listening == null && it.model === model && it.submit(voiceSource)
        }
        if (sequence == null) {
            endVoiceFollowUp()
            if (voiceSource != null) return false
        }
        val strip = panel?.agentStrip
        val launchers = panel?.launchers
        clearTurn()
        return try {
            val context = if (sequence == null) previous else sequence.previous
            val goal = text.trim()
            val separate = pipWorkspace == PipWorkspace.BACKGROUND
            val nativeTimer = !separate && call == null && listening?.prepared == null && !model.config.isRealtime &&
                parseCommand(goal) is Command.Timer
            val modern = quickNavigation && agentScreenAccess && !classicPlanner &&
                viewer == null && !nativeTimer && !wantsEmailDraft(goal) && !agentLive && !earlyPlanning &&
                call?.crossedWindow != true
            val teach = PipLibrary.takeLesson(model, modern && !separate && fromChat &&
                !ChatTasks.privateMode && call == null && voiceSource == null)
            if (separate) {
                if (!modern || call != null || voiceSource != null || attached != null || pipDisplayId == null) {
                    android.widget.Toast.makeText(this, R.string.pip_work_unavailable, android.widget.Toast.LENGTH_LONG).show()
                    collapse()
                    return false
                }
                background = PipDisplay(this) { showHandle() }
            }
            ChatTasks.start(this, goal)
            val run = if (modern) {
                PipRun(this, manager, model, goal, if (separate) null else originWindow, listening, strip,
                    if (separate) context?.withoutScreen() else context, call, voiceSource, attached,
                    launchers, teach = teach, spoken = spoken)
            } else {
                AgentRun(this, manager, model, goal, originWindow, listening, strip, context, call, voiceSource, viewer, attached, spoken = spoken)
            }
            agent = run
            run.start()
            true
        } catch (_: RuntimeException) {
            endVoiceFollowUp()
            collapse()
            false
        }
    }

    internal fun openConversation(live: Boolean = false) =
        openApp(if (live) LiveSettings::class.java else ControlActivity::class.java)

    internal fun openVoiceSettings() = openApp(VoiceSettings::class.java)

    private fun openApp(destination: Class<out Activity>) {
        if (background == null) showHandle()
        val home = Intent(this, destination)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        try {
            startActivity(home)
        } catch (_: ActivityNotFoundException) {
            android.widget.Toast.makeText(this, R.string.control_unavailable, android.widget.Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            android.widget.Toast.makeText(this, R.string.control_unavailable, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    internal fun barOptions() {
        if (showHandle()) openPanel(LocalVoice(this), null, listen = false, optionsNow = true)
    }

    internal fun barMicrophone() {
        if (LiveCallService.active) {
            showHandle()
            return
        }
        val voice = LocalVoice(this)
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (idle) openPanel(voice, null, listen = true)
            else android.widget.Toast.makeText(this, pipMicrophoneOffMessage(voice), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val previous = replacementContext()
        if (showHandle()) openPanel(voice, null, listen = true, previous = previous)
    }

    internal fun open(voice: LocalVoice = LocalVoice(this), initialGoal: String? = null, listen: Boolean = false) {
        if (agent != null) return
        openPanel(voice, initialGoal, listen)
    }

    private fun openPanel(
        voice: LocalVoice, initialGoal: String?, listen: Boolean, resumeAt: SelectionSource? = null,
        optionsNow: Boolean = false, previous: PreviousExchange? = null
    ) {
        val pip = handle ?: return
        if (panel != null) return
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return hide()
        try {
            if (resumeAt == null) dismissComposer()
            val current = ControlPanel(this, manager, voice, pip, previous)
            panel = current
            current.show(initialGoal, listen, resumeAt, optionsNow)
        } catch (_: RuntimeException) {
            hide()
        }
    }

    internal fun startVoiceFollowUp(model: ModelSession, voice: LocalVoice, origin: SelectionSource): Boolean {
        endVoiceFollowUp()
        val sequence = VoiceSequence(this, model, voice, origin)
        if (!sequence.valid()) return false
        voiceSequence = sequence
        if (sequence.watchEdits) watchContent(observingContent)
        val deadline = Runnable { if (voiceSequence === sequence) showHandle() }
        voiceDeadline = deadline
        main.postDelayed(deadline, FollowUpVoice.LIMIT_MS)
        return true
    }

    internal fun voiceWindowMatches(source: SelectionSource) =
        tree.activeWindowId() == source.windowId && !keyboardVisible()

    internal fun voiceDestinationReady(screen: ControlScreen) {
        voiceSequence?.destinationReady(screen)
    }

    internal fun canResumeVoice(model: ModelSession, source: SelectionSource) =
        voiceSequence?.let {
            it.model === model && it.valid() && it.flow.listening && voiceWindowMatches(source)
        } == true

    internal fun monitorVoice(
        run: ActiveTask, source: SelectionSource, goal: String, strip: AgentStrip, verifiedArrival: Boolean = false
    ) {
        val sequence = voiceSequence ?: return
        fun start() {
            if (agent === run && voiceSequence === sequence && sequence.flow.running)
                sequence.monitor(source, goal, strip, verifiedArrival)
        }
        if (strip.visible) start() else strip.afterPreview(::start)
    }

    internal fun revokeSession(model: ModelSession) {
        if (Looper.myLooper() != Looper.getMainLooper()) main.post { revokeSession(model) }
        else if (composer?.model === model || voiceSequence?.model === model || agent?.uses(model) == true ||
            panel?.uses(model) == true) {
            showHandle()
        }
    }

    internal fun turnOffVoiceFollowUp() {
        if (voiceSequence != null) showHandle()
    }

    internal fun endVoiceFollowUp() {
        val sequence = voiceSequence
        voiceSequence = null
        sequence?.close()
        if (sequence?.watchEdits == true) watchContent(observingContent)
        voiceResume?.let(main::removeCallbacks)
        voiceResume = null
        voiceDeadline?.let(main::removeCallbacks)
        voiceDeadline = null
    }

    // A retained answer can sit under the listening pill. Keep it when typing takes over.
    internal fun retireAnswerMic(): Boolean {
        if (agent == null || voiceSequence == null) return false
        endVoiceFollowUp()
        val listening = panel
        panel = null
        listening?.close()
        return true
    }

    internal fun queueVoiceFollowUp(
        run: ActiveTask, source: SelectionSource, goal: String, answer: String, keepAnswer: Boolean = false,
        drawing: InkDrawing? = null, status: ExchangeStatus = ExchangeStatus.COMPLETE
    ): Boolean {
        val sequence = voiceSequence ?: return false
        if (agent !== run || !sequence.complete(source, goal, answer, drawing, run.interval, run.reference, status,
                run.returnPlace, run.publicSearch, run.answeredAside)) return false
        val resume = Runnable {
            voiceResume = null
            if (voiceSequence !== sequence || agent !== run) return@Runnable
            if (!sequence.valid() || !voiceWindowMatches(source) || !sequence.flow.resume()) {
                showHandle()
                return@Runnable
            }
            // Keep a displayed answer readable while the next listening pill is open.
            if (!keepAnswer) collapse()
            openPanel(sequence.voice, null, listen = false, resumeAt = source)
        }
        voiceResume = resume
        main.postDelayed(resume, if (keepAnswer) 120L else 450L)
        return true
    }

    // Pip and the keyboard can temporarily hold focus above the same app.
    internal fun sameWindow(id: Int): Boolean = try {
        val workspace = background
        if (workspace != null) {
            if (workspace.displayId == null) id == Display.INVALID_DISPLAY
            else workspace.active && tree.activeWindowId() == id
        } else withWindows { windows ->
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
        background == null && manager.currentWindowMetrics.windowInsets.isVisible(WindowInsets.Type.ime()) || withWindows { windows ->
            windows.any {
                it.displayId == workDisplay && it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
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
        flyTo(tip, swipe, step is ControlStep.Point, above, arrived,
            hold = step is ControlStep.Tap && step.hold, drag = step is ControlStep.Drag)
    }

    internal fun flySwipe(start: PointF, end: PointF, arrived: () -> Unit) {
        val tip = PointF(start.x - area.left, start.y - area.top)
        flyTo(tip, PointF(end.x - start.x, end.y - start.y), false, true, arrived)
    }

    internal fun flyToPoint(x: Int, y: Int, arrived: () -> Unit) {
        val tip = PointF((x - area.left).toFloat(), (y - area.top).toFloat())
        flyTo(tip, null, false, tip.y >= ui.dp(40), arrived)
    }

    private fun flyTo(
        tip: PointF, swipe: PointF?, indicate: Boolean, above: Boolean, arrived: () -> Unit,
        hold: Boolean = false, drag: Boolean = false
    ) {
        if (background != null) return arrived()
        val from = lastTip ?: PointF(anchorX + size / 2f, anchorY + size / 2f)
        val cursor = pointer ?: PipCursor(this).also { pointer = it }
        val animate = ValueAnimator.areAnimatorsEnabled()
        val bounds = cursor.window(area, from, tip, swipe.takeIf { animate || drag }, animate)
        val old = cursor.layoutParams as? LayoutParams
        if (cursor.parent == null || old == null || old.x != area.left + bounds.left || old.y != area.top + bounds.top ||
            old.width != bounds.width() || old.height != bounds.height()) {
            val params = layout(bounds.width()).apply {
                height = bounds.height()
                x += bounds.left
                y += bounds.top
                flags = flags or LayoutParams.FLAG_NOT_TOUCHABLE
            }
            try {
                // Older versions can animate window moves independently of the cursor.
                if (cursor.parent != null && Build.VERSION.SDK_INT < 34) manager.removeViewImmediate(cursor)
                if (cursor.parent == null) manager.addView(cursor, params) else manager.updateViewLayout(cursor, params)
            } catch (_: RuntimeException) {
                return collapse()
            }
        }
        fun local(p: PointF) = PointF(p.x - bounds.left, p.y - bounds.top)
        cursor.fly(local(from), local(tip), swipe, indicate, above, hold, drag, animate) {
            lastTip = PointF(tip.x + (swipe?.x ?: 0f), tip.y + (swipe?.y ?: 0f))
            arrived()
        }
    }

    internal fun clearCursor() {
        livePointWindow = null
        val cursor = pointer ?: return
        cursor.clear()
        if (cursor.parent != null) manager.removeViewImmediate(cursor)
    }

    internal fun waitAtContact() = pointer?.waitAtContact()
    internal fun cursorDispatched() = pointer?.dispatched()

    internal fun liveStrip(pointWindow: Int? = null, sharing: Boolean = false): AgentStrip {
        if (sharing) clearTurn(pointWindow) else collapse(pointWindow)
        check(connected === this && handle != null)
        return AgentStrip(this, manager).apply { show(sharing) }
    }

    internal fun finishCard() {
        if (typing) {
            endVoiceFollowUp()
            collapse(keepInput = true)
        } else showHandle()
    }

    internal fun collapse(pointWindow: Int? = null, keepInput: Boolean = false) {
        main.removeCallbacks(offerInput)
        if (!keepInput) dismissComposer()
        leaveVisible(emptyList())
        express(PipMood.IDLE)
        panelStart?.let(main::removeCallbacks)
        panelStart = null
        val run = agent
        agent = null
        run?.close()
        if (run != null) ChatTasks.cancel()
        background?.close()
        background = null
        // A verified point can outlive its task while the call listens again.
        if (pointWindow != null && pointer?.isShown == true && sameWindow(pointWindow)) {
            livePointWindow = pointWindow
        } else clearCursor()
        val active = panel
        panel = null
        active?.close()
        syncHandleVisibility()
    }

    internal fun hide() {
        LiveCallService.stop()
        endVoiceFollowUp()
        collapse()
        handle?.let { if (it.parent != null) manager.removeViewImmediate(it) }
        handle = null
        lastTip = null
    }

    private var observingContent = false

    // A task and an interruptible voice session can independently need edit events.
    internal fun watchContent(requested: Boolean) {
        observingContent = requested
        val enabled = requested || voiceSequence?.watchEdits == true
        val info = serviceInfo ?: return
        val content = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED or
            AccessibilityEvent.TYPE_VIEW_SELECTED or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        val types = if (enabled) info.eventTypes or content else info.eventTypes and content.inv()
        if (types == info.eventTypes) return
        info.eventTypes = types
        info.notificationTimeout = if (enabled) 24L else 60L
        serviceInfo = info
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) tree.windowState(event)
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
            event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0) tree.windowRemoved(event.windowId)
        val window = event == null || event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (window) {
            background?.update()
            livePointWindow?.let { if (pointer?.isShown != true || !sameWindow(it)) clearCursor() }
            voiceSequence?.windowChanged()
            panel?.checkWindow()
            agent?.checkWindow()
        }
        if (event == null || event.packageName == packageName) return
        // setText can replace a field with only a content change event.
        val edited = event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT != 0 &&
            event.className?.let { it.contains("EditText") || it.endsWith("AutoCompleteTextView") } == true
        if (edited) voiceSequence?.edited(event.windowId)
        panel?.contentChanged(event.windowId, edited)
        agent?.screenChanged(event.windowId, window, edited)
    }

    override fun onInterrupt() = hide()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!showing) return
        val launch = agent?.launchStrip
        if (LiveCallService.active || launch != null || background != null) {
            val bounds = safeArea()
            // The live strip measures text in pixels when Android creates its views.
            val typography = ActivityInfo.CONFIG_FONT_SCALE or ActivityInfo.CONFIG_FONT_WEIGHT_ADJUSTMENT or
                ActivityInfo.CONFIG_LOCALE or ActivityInfo.CONFIG_LAYOUT_DIRECTION or ActivityInfo.CONFIG_DENSITY
            val restyle = overlayConfig.updateFrom(newConfig) and typography != 0
            if (!restyle && bounds == area) return
            area = bounds
            lastTip = null
            try {
                handle?.let {
                    it.contentDescription = getString(R.string.control_open_panel)
                    manager.updateViewLayout(it, handlePosition())
                }
                if (LiveCallService.active) {
                    if (restyle) dismissComposer()
                    LiveCallService.displayChanged()
                } else if (!restyle && launch?.visible == true) {
                    clearCursor()
                    launch.resizeForLaunch()
                    PipTiming.mark("launch_resized")
                } else {
                    hide()
                    showHandle()
                }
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
        hide()
        if (connected === this) {
            connection.clear()
            ChatTasks.onConnectionChanged()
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
