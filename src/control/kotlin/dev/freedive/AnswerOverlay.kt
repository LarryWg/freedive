package dev.freedive

import android.animation.ValueAnimator
import android.content.ClipboardManager
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.text.LineBreaker
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.view.doOnNextLayout
import kotlin.math.abs
import kotlin.math.roundToInt

internal class AnswerOverlay(
    private val service: ControlService,
    private val manager: WindowManager,
    private val liveBounds: (() -> Rect?)? = null,
    private val voice: Boolean = liveBounds != null
) : AutoCloseable {
    private val transcript = liveBounds != null
    private var card: Card? = null

    fun windowsChanged() = card?.refreshLayout()

    fun show(
        answer: AgentAction.Answer, screen: AgentScreen?, compose: Boolean = false, evidence: List<InkBox> = emptyList(),
        onFollowUp: (String) -> Boolean
    ): Boolean {
        if (!isValidAnswer(answer, screen)) return false
        return display(answer.text, AnswerPlacement(screen, answer.anchor, evidence), compose = compose, onFollowUp = onFollowUp)
    }

    fun showError(message: String, screen: AgentScreen? = null): Boolean =
        !transcript && message.isNotBlank() && display(message, AnswerPlacement(screen, null), stopped = true)

    private var captionDismissed = false

    fun showCaption(text: String, newTurn: Boolean) {
        if (!transcript) return
        if (newTurn) {
            close()
            captionDismissed = false
        }
        if (captionDismissed) return
        if (text.isBlank() || !safeReplyText(text)) return close()
        val active = card
        if (active == null) display(text, AnswerPlacement(null, null))
        else active.updateCaption(text)
    }

    fun show(draft: AgentAction.Draft) = display(draft.body, AnswerPlacement(null, null), draft)

    private fun display(
        text: String, placement: AnswerPlacement, draft: AgentAction.Draft? = null,
        stopped: Boolean = false, compose: Boolean = false, onFollowUp: ((String) -> Boolean)? = null
    ): Boolean {
        if (card != null) return false
        return try {
            val view = Card(text, placement, draft, stopped, onFollowUp != null)
            if (onFollowUp != null && !service.showReplyComposer(compose, onFollowUp)) return false
            card = view
            if (!view.measure()) {
                close()
                return false
            }
            view.attach()
            true
        } catch (_: RuntimeException) {
            close()
            false
        }
    }

    override fun close() {
        val active = card ?: return
        card = null
        active.detach()
    }

    private inner class Card(
        reply: String, private val placement: AnswerPlacement, private val draft: AgentAction.Draft?,
        private val stopped: Boolean, private val hasComposer: Boolean
    ) {
        private val ui = ControlViews(service)
        private val bubble = draft == null && !stopped
        private val titleId = when {
            stopped -> R.string.agent_stopped
            draft != null -> R.string.pip_draft_title
            else -> R.string.pip_answer_title
        }
        private val params = service.layout().apply {
            flags = flags or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            softInputMode = LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            title = service.getString(titleId)
        }
        private val timeout = service.feedbackTimeout(when {
            stopped -> 12_000
            draft != null -> 120_000
            else -> 45_000
        })
        private val dismiss = Runnable {
            if (card === this) {
                if (transcript) captionDismissed = true
                close()
                if (!transcript) service.finishCard()
            }
        }
        private var viewport: InkBox? = null
        private var moved = false
        private val expire = Runnable {
            if (!transcript && service.typing) resetTimeout() else dismiss.run()
        }
        private val body = ui.label(size = 19, color = ui.primaryText).apply {
            id = if (stopped) R.id.screen_progress else R.id.pip_answer_text
            if (bubble) {
                textSize = 17f
                typeface = android.graphics.Typeface.create(ui.font, 520, false)
            } else if (draft != null) textSize = 16f
            else if ('\n' !in reply && paint.measureText(reply) <= ui.dp(270)) typeface = ui.strong
            else textSize = 17f
            breakStrategy = if (draft == null) LineBreaker.BREAK_STRATEGY_BALANCED else LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
            setLineSpacing(ui.dp(3).toFloat(), 1f)
            setPadding(ui.dp(10), 0, ui.dp(10), 0)
            setText(reply)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        private val textArea = ScrollView(service)
        private val root = object : FrameLayout(service) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_OUTSIDE -> {
                        if (!service.typing && !service.onHandle(event) && !service.keyboardVisible()) dismiss.run()
                        return true
                    }
                    MotionEvent.ACTION_DOWN -> {
                        service.retireAnswerMic()
                        removeCallbacks(expire)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> resetTimeout()
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            id = if (stopped) R.id.agent_panel else R.id.pip_answer
            accessibilityPaneTitle = service.getString(titleId)
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSaveFromParentEnabled = false
            isForceDarkAllowed = false
            val margin = ui.dp(8)
            setPadding(margin, margin, margin, margin)
            if (bubble) {
                // Reserve the outer margin for the border and elevation shadow.
                clipToPadding = false
                clipChildren = false
                textArea.apply {
                    id = R.id.pip_answer_drag
                    contentDescription = service.getString(R.string.pip_answer_move)
                    filterTouchesWhenObscured = true
                    setOnClickListener { switchSide() }
                    setOnTouchListener(Drag())
                }
                addView(PipReplyBubble(ui, textArea, body, voice, dismiss, transcript), WRAP_CONTENT, WRAP_CONTENT)
            } else {
                addView(paper(), MATCH_PARENT, WRAP_CONTENT)
            }
        }

        private fun paper() = ui.column().apply {
            minimumWidth = ui.dp(if (stopped) 244 else 204)
            setPadding(0, 0, 0, ui.dp(15))
            background = ui.shape(service.getColor(R.color.pip_paper), 23).apply {
                orientation = GradientDrawable.Orientation.TL_BR
                colors = if (ui.dark) intArrayOf(ui.surface, ui.ink) else
                    intArrayOf(ui.surface, ui.card, ui.ink)
                setStroke(ui.dp(1), ui.stroke)
            }
            elevation = ui.dp(5).toFloat()
            addView(header(), MATCH_PARENT, ui.dp(50))
            addView(textArea.apply {
                isVerticalScrollBarEnabled = true
                verticalScrollbarThumbDrawable = ui.shape(ui.mint, 2).apply {
                    setSize(ui.dp(3), ui.dp(18))
                }
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(ui.dp(8))
                addView(if (draft == null) body else draftContent(draft), MATCH_PARENT, WRAP_CONTENT)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f).apply {
                marginStart = ui.dp(8)
                marginEnd = ui.dp(8)
            })
        }

        fun updateCaption(text: String) {
            if (body.text.toString() == text) return
            val atEnd = !textArea.canScrollVertically(1)
            body.text = text
            viewport = null
            if (atEnd) root.doOnNextLayout { textArea.scrollTo(0, body.height) }
            // More words may arrive before Android attaches the first window.
            if (root.isAttachedToWindow) refreshLayout() else refresh.run()
            resetTimeout()
        }

        private fun resetTimeout() {
            root.removeCallbacks(expire)
            root.postDelayed(expire, timeout)
        }

        private fun draftContent(note: AgentAction.Draft) = with(ui) {
            column().apply {
                line(label(size = 19, color = primaryText).apply {
                    id = R.id.pip_draft_subject
                    typeface = strong
                    text = note.subject
                    setPadding(dp(10), 0, dp(10), 0)
                    isAccessibilityHeading = true
                }, 0)
                line(body)
                val copy = button(R.string.pip_draft_copy, R.id.pip_draft_copy, ui.surface).apply {
                    setTextColor(ui.mint)
                    setOnClickListener {
                        if (this@AnswerOverlay.card !== this@Card) return@setOnClickListener
                        try {
                            service.getSystemService(ClipboardManager::class.java).setPrimaryClip(note.clip())
                            setText(R.string.pip_draft_copied)
                        } catch (_: RuntimeException) {
                            Toast.makeText(service, R.string.pip_draft_copy_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                val open = button(R.string.pip_draft_open, R.id.pip_draft_open, service.getColor(R.color.pip_iris)).apply {
                    setTextColor(service.getColor(R.color.pip_paper))
                    setOnClickListener {
                        if (this@AnswerOverlay.card !== this@Card) return@setOnClickListener
                        try {
                            service.startActivity(note.mailIntent())
                            dismiss.run()
                        } catch (_: RuntimeException) {
                            Toast.makeText(service, R.string.pip_draft_open_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                }
                row(copy, open, gap = 16, stack = compact)
            }
        }

        private fun header() = LinearLayout(service).apply {
            val handle = FrameLayout(service).apply {
                id = R.id.pip_answer_drag
                contentDescription = service.getString(if (draft == null) R.string.pip_answer_move else R.string.pip_draft_move)
                filterTouchesWhenObscured = true
                setOnClickListener { switchSide() }
                setOnTouchListener(Drag())
                val name = ui.title(if (stopped || draft != null) titleId else R.string.pip_answer_name, 15).apply {
                    if (stopped) id = R.id.agent_state
                    setTextColor(if (stopped) ui.rose else ui.mint)
                    maxLines = 1
                    importantForAccessibility = if (stopped) View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        else View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(name, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL or Gravity.START).apply {
                    marginStart = ui.dp(18)
                })
                if (!ui.compact) addView(View(service).apply {
                    background = ui.shape(ui.stroke, 2)
                }, FrameLayout.LayoutParams(ui.dp(24), ui.dp(3), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                    marginStart = ui.dp(25)
                    topMargin = ui.dp(7)
                })
            }
            addView(handle, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            if (stopped) {
                addView(ui.button(R.string.close, R.id.agent_action, 0).apply {
                    setTextColor(ui.mint)
                    textSize = 14f
                    setOnClickListener { dismiss.run() }
                }, WRAP_CONTENT, MATCH_PARENT)
            } else {
                val closeLabel = if (draft == null) R.string.pip_answer_close else R.string.pip_draft_close
                addView(ui.iconButton(R.drawable.answer_close, closeLabel, 0, ui.primaryText).apply {
                    id = R.id.pip_answer_close
                    setOnClickListener { dismiss.run() }
                }, ui.dp(50), MATCH_PARENT)
            }
        }

        private fun safeArea(minWidth: Int, minHeight: Int): InkBox? {
            val metrics = manager.currentWindowMetrics
            val area = Rect(metrics.bounds)
            val insets = metrics.windowInsets
            val imeBottom = area.bottom - insets.getInsets(WindowInsets.Type.ime()).bottom
            area.inset(insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or
                WindowInsets.Type.systemGestures() or WindowInsets.Type.displayCutout()))
            area.bottom = minOf(area.bottom, imeBottom)
            if (area.width() < minWidth || area.height() < minHeight) return null
            var safe = InkBox(area.left, area.top, area.right, area.bottom)
            // Some keyboards report only a partial inset during their exit.
            service.withWindows { windows ->
                for (window in windows) {
                    if (window.displayId != Display.DEFAULT_DISPLAY ||
                        window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
                    val keyboard = Rect().also(window::getBoundsInScreen)
                    val box = InkBox(keyboard.left, keyboard.top, keyboard.right, keyboard.bottom)
                    safe = safe.clearOfKeyboard(box, minWidth, minHeight) ?: return null
                }
            }
            // A bottom dock leaves the space above it available for the answer.
            val controls = liveBounds?.invoke()?.takeUnless(Rect::isEmpty) ?: service.composerBounds
            val gap = ui.dp(10)
            val free = when {
                controls == null -> safe.copy(top = safe.top + service.size + gap)
                controls.centerY() > safe.centerY -> safe.copy(bottom = minOf(safe.bottom, controls.top - gap))
                else -> safe.copy(top = maxOf(safe.top, controls.bottom + gap))
            }
            return free.takeIf { it.height >= minHeight }
        }

        private fun keepPipVisible() {
            if (!transcript) service.leaveVisible(listOf(Rect(params.x, params.y,
                params.x + params.width, params.y + params.height)))
        }

        fun measure(): Boolean {
            val minWidth = ui.dp(if (bubble) 124 else 160)
            val minimum = if (bubble) maxOf(ui.dp(64), ui.dp(38) + body.lineHeight)
                else ui.dp(81) + body.lineHeight
            val area = safeArea(minWidth, minimum)
            if (area == null) {
                // A landscape keyboard can leave room for the composer alone.
                if (service.composerBounds == null) return false
                viewport = null
                root.visibility = View.INVISIBLE
                return true
            }
            if (area == viewport) return true
            root.visibility = View.VISIBLE
            val gap = ui.dp(4)
            val available = placement.maxWidth(area, minWidth, minimum, gap)
            val widest = minOf(available, ui.dp(350))
            val preferred = if (draft == null) minOf(ui.dp(335), area.height / 2)
                else minOf(ui.dp(540), area.height * 4 / 5)
            val limit = maxOf(minimum, preferred)
            fun layout(cap: Int): InkBox {
                val width = MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST)
                root.measure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
                val target = placement.maxHeight(area, root.measuredWidth, minimum, gap)
                if (target < root.measuredHeight) root.measure(width, MeasureSpec.makeMeasureSpec(target, MeasureSpec.AT_MOST))
                if (moved) return area.fit(params.x, params.y, root.measuredWidth, root.measuredHeight)
                if (transcript) {
                    val above = (service.composerBounds?.centerY() ?: 0) > area.centerY
                    val y = if (above) area.bottom - root.measuredHeight - gap else area.top + gap
                    return area.fit(area.centerX - root.measuredWidth / 2, y, root.measuredWidth, root.measuredHeight)
                }
                return placement.place(area, root.measuredWidth, root.measuredHeight, gap)
            }
            var bounds = layout(widest)
            if (!moved && draft == null) {
                // Fit around evidence first. Keep readable lines when the screen is crowded.
                fun cost(box: InkBox): Double {
                    val overflow = (body.measuredHeight - textArea.measuredHeight).coerceAtLeast(0)
                    return placement.coveredControls(box) +
                        (overflow * 2.0 + box.height * 0.12) / body.lineHeight.coerceAtLeast(1)
                }
                var covered = placement.coveredEvidence(area, bounds)
                var score = cost(bounds)
                var best = widest
                var last = widest
                for (cap in listOf(ui.dp(294), ui.dp(238))) {
                    if (covered == 0L && placement.coveredControls(bounds) == 0.0) break
                    if (cap >= bounds.width) continue
                    val candidate = layout(cap)
                    last = cap
                    val overlap = placement.coveredEvidence(area, candidate)
                    val next = cost(candidate)
                    if (overlap < covered || overlap == covered && next < score) {
                        covered = overlap
                        score = next
                        bounds = candidate
                        best = cap
                    }
                }
                if (last != best) layout(best)
            }
            params.x = bounds.left
            params.y = bounds.top
            params.width = bounds.width
            params.height = bounds.height
            viewport = area
            keepPipVisible()
            return true
        }

        private val refresh = Runnable {
            if (card !== this) return@Runnable
            val previous = viewport
            try {
                if (!measure()) dismiss.run()
                else if (viewport != previous) manager.updateViewLayout(root, params)
            } catch (_: RuntimeException) {
                dismiss.run()
            }
        }

        fun refreshLayout() {
            // The keyboard window may outlive its last inset.
            root.removeCallbacks(refresh)
            root.postOnAnimation(refresh)
        }

        fun attach() {
            root.setOnApplyWindowInsetsListener { view, insets ->
                view.removeCallbacks(refresh)
                view.post(refresh)
                insets
            }
            manager.addView(root, params)
            if (!transcript) service.express(if (stopped) PipMood.ERROR else PipMood.DONE)
            if (!bubble && ValueAnimator.areAnimatorsEnabled()) {
                root.translationY = ui.dp(4).toFloat()
                root.animate().translationY(0f).setDuration(135).start()
            }
            resetTimeout()
        }

        fun detach() {
            if (hasComposer) service.dismissReplyComposer()
            root.removeCallbacks(expire)
            root.removeCallbacks(refresh)
            root.animate().cancel()
            if (root.parent != null) manager.removeViewImmediate(root)
        }

        private fun switchSide() {
            val area = viewport ?: return
            move(params.x, if (params.y + params.height / 2 < area.centerY) area.bottom - params.height else area.top)
        }

        private fun move(x: Int, y: Int) {
            if (card !== this) return
            val pos = viewport?.fit(x, y, params.width, params.height) ?: return
            if (params.x == pos.left && params.y == pos.top) return
            moved = true
            params.x = pos.left
            params.y = pos.top
            keepPipVisible()
            try {
                manager.updateViewLayout(root, params)
            } catch (_: RuntimeException) {
                dismiss.run()
            }
        }

        private inner class Drag : View.OnTouchListener {
            private val slop = ViewConfiguration.get(service).scaledTouchSlop
            private var tracking = false
            private var dragging = false
            private var startX = 0f
            private var startY = 0f
            private var x = 0
            private var y = 0

            override fun onTouch(view: View, event: MotionEvent): Boolean {
                if (view === textArea && (view.canScrollVertically(1) || view.canScrollVertically(-1))) return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        startY = event.rawY
                        x = params.x
                        y = params.y
                        dragging = false
                        tracking = true
                    }
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> tracking = false
                    MotionEvent.ACTION_MOVE -> if (tracking) {
                        val dx = event.rawX - startX
                        val dy = event.rawY - startY
                        if (abs(dx) > slop || abs(dy) > slop) dragging = true
                        if (dragging) move(x + dx.roundToInt(), y + dy.roundToInt())
                    }
                    MotionEvent.ACTION_UP -> if (tracking && !dragging) view.performClick()
                }
                return true
            }
        }
    }
}
