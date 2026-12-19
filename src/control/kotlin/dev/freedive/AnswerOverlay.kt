package dev.freedive

import android.annotation.SuppressLint
import android.animation.ValueAnimator
import android.content.ClipboardManager
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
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
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.view.isVisible
import kotlin.math.abs
import kotlin.math.roundToInt

internal class AnswerOverlay(
    private val service: ControlService,
    private val manager: WindowManager
) : AutoCloseable {
    private var card: Card? = null

    fun show(answer: AgentAction.Answer, screen: AgentScreen?, onFollowUp: (String) -> Boolean): Boolean {
        if (!isValidAnswer(answer, screen)) return false
        return display(answer.text, AnswerPlacement(screen, answer.anchor), onFollowUp = onFollowUp)
    }

    fun show(draft: AgentAction.Draft) = display(draft.body, AnswerPlacement(null, null), draft)

    private fun display(
        text: String, placement: AnswerPlacement, draft: AgentAction.Draft? = null,
        onFollowUp: ((String) -> Boolean)? = null
    ): Boolean {
        if (card != null) return false
        return try {
            val view = Card(text, placement, draft, onFollowUp)
            if (!view.measure()) return false
            card = view
            view.attach()
            true
        } catch (_: RuntimeException) {
            close()
            false
        }
    }

    fun talking(on: Boolean, interrupt: () -> Unit) {
        card?.talking(on, interrupt)
    }

    override fun close() {
        val active = card ?: return
        card = null
        active.detach()
    }

    private inner class Card(
        reply: String, private val placement: AnswerPlacement, private val draft: AgentAction.Draft?,
        private val onFollowUp: ((String) -> Boolean)?
    ) {
        private val ui = ControlViews(service)
        private val titleId = if (draft == null) R.string.pip_answer_title else R.string.pip_draft_title
        private val params = service.layout().apply {
            flags = flags or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            softInputMode = LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            title = service.getString(titleId)
        }
        private val timeout = service.getSystemService(AccessibilityManager::class.java)
            .getRecommendedTimeoutMillis(if (draft == null) 45_000 else 120_000, AccessibilityManager.FLAG_CONTENT_TEXT or
                AccessibilityManager.FLAG_CONTENT_CONTROLS).toLong()
        private val dismiss = Runnable {
            if (card === this) {
                close()
                service.showHandle()
            }
        }
        private var viewport: InkBox? = null
        private var portrait: ImageView? = null
        private val quiet = ui.button(R.string.pip_stop_talking, R.id.pip_stop_talking, service.getColor(R.color.pip_iris)).apply {
            setTextColor(service.getColor(R.color.pip_paper))
            visibility = View.GONE
        }
        private var moved = false
        private var editing = false
        private val input = if (onFollowUp == null) null else ui.field(R.string.pip_follow_up, R.id.pip_follow_up).apply {
            background = null
            minHeight = ui.dp(48)
            setPaddingRelative(ui.dp(14), 0, 0, 0)
            setTextColor(ui.ink)
            setHintTextColor(service.getColor(R.color.pip_subtle))
            imeOptions = (imeOptions and EditorInfo.IME_MASK_ACTION.inv()) or EditorInfo.IME_ACTION_SEND or
                EditorInfo.IME_FLAG_NO_FULLSCREEN
            setOnFocusChangeListener { _, focused -> if (focused) edit() }
            setOnClickListener { edit() }
            onEditorSubmit(EditorInfo.IME_ACTION_SEND) { submit() }
        }
        private val body = ui.label(size = 19, color = ui.ink).apply {
            id = R.id.pip_answer_text
            if (draft != null) textSize = 16f
            else if ('\n' !in reply && paint.measureText(reply) <= ui.dp(270)) typeface = ui.strong
            else textSize = 17f
            breakStrategy = if (draft == null) LineBreaker.BREAK_STRATEGY_BALANCED else LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
            setLineSpacing(ui.dp(3).toFloat(), 1f)
            setPadding(ui.dp(10), 0, ui.dp(10), 0)
            setText(reply)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        private val root = object : FrameLayout(service) {
            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (hasWindowFocus && editing) input?.windowInsetsController?.show(WindowInsets.Type.ime())
            }

            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_OUTSIDE -> {
                        if (!editing || !service.keyboardVisible()) dismiss.run()
                        return true
                    }
                    MotionEvent.ACTION_DOWN -> removeCallbacks(dismiss)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> resetTimeout()
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            id = R.id.pip_answer
            isFocusableInTouchMode = true
            accessibilityPaneTitle = service.getString(titleId)
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSaveFromParentEnabled = false
            isForceDarkAllowed = false
            val margin = ui.dp(8)
            setPadding(margin, margin, margin, margin)
            val paper = ui.column().apply {
                minimumWidth = ui.dp(if (input == null) 204 else 266)
                setPadding(0, 0, 0, ui.dp(if (input == null) 15 else 10))
                background = ui.shape(service.getColor(R.color.pip_paper), 23).apply {
                    orientation = GradientDrawable.Orientation.TL_BR
                    colors = intArrayOf(0xFFF1ECFF.toInt(), 0xFFFFFEFD.toInt(), 0xFFFFF6EE.toInt())
                    setStroke(ui.dp(1), 0x30222136)
                }
                elevation = ui.dp(5).toFloat()
                addView(header(), MATCH_PARENT, ui.dp(50))
                addView(ScrollView(service).apply {
                    isVerticalScrollBarEnabled = true
                    verticalScrollbarThumbDrawable = ui.shape(0x556350CC, 2).apply {
                        setSize(ui.dp(3), ui.dp(18))
                    }
                    isVerticalFadingEdgeEnabled = true
                    setFadingEdgeLength(ui.dp(8))
                    addView(if (draft == null) body else draftContent(draft), MATCH_PARENT, WRAP_CONTENT)
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f).apply {
                    marginStart = ui.dp(8)
                    marginEnd = ui.dp(8)
                })
                if (draft == null) addView(quiet, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    marginStart = ui.dp(10)
                    marginEnd = ui.dp(10)
                    topMargin = ui.dp(10)
                })
                if (input != null) addView(composer(input), LinearLayout.LayoutParams(MATCH_PARENT, ui.dp(48)).apply {
                    marginStart = ui.dp(10)
                    marginEnd = ui.dp(10)
                    topMargin = ui.dp(10)
                })
            }
            addView(paper, MATCH_PARENT, WRAP_CONTENT)
        }

        private fun composer(field: EditText) = LinearLayout(service).apply {
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            background = ui.shape(0xEFFFFFFF.toInt(), 24).apply {
                setStroke(ui.dp(1), service.getColor(R.color.pip_stroke))
            }
            addView(field, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            val iris = service.getColor(R.color.pip_iris)
            val send = ui.iconButton(R.drawable.pip_send, R.string.pip_follow_up_send, iris,
                service.getColor(R.color.pip_paper)).apply {
                id = R.id.pip_follow_up_send
                background = InsetDrawable(background, ui.dp(6))
                isEnabled = false
                alpha = 0.45f
                setOnClickListener { submit() }
            }
            addView(send, ui.dp(48), MATCH_PARENT)
            field.onEdit {
                send.isEnabled = !field.text.isNullOrBlank()
                send.alpha = if (send.isEnabled) 1f else 0.45f
                resetTimeout()
            }
        }

        private fun resetTimeout() {
            root.removeCallbacks(dismiss)
            root.postDelayed(dismiss, if (editing) maxOf(timeout, 120_000L) else timeout)
        }

        private fun edit() {
            if (card !== this || input == null) return
            if (!editing) {
                editing = true
                params.flags = params.flags and LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                try {
                    manager.updateViewLayout(root, params)
                } catch (_: RuntimeException) {
                    return dismiss.run()
                }
                input.requestFocus()
                resetTimeout()
            }
            if (input.hasWindowFocus()) input.windowInsetsController?.show(WindowInsets.Type.ime())
        }

        private fun submit() {
            if (card !== this || input == null || onFollowUp == null) return
            val goal = input.text.toString().trim()
            if (goal.isBlank()) return
            if (parseCommand(goal) == Command.Stop) return dismiss.run()
            if (input.text.hasAmbiguousFormatting() || !validAgentGoal(goal)) {
                Toast.makeText(service, R.string.model_refused, Toast.LENGTH_SHORT).show()
                return
            }
            if (!onFollowUp(goal)) {
                dismiss.run()
                Toast.makeText(service, R.string.pip_follow_up_expired, Toast.LENGTH_SHORT).show()
            }
        }

        private fun draftContent(note: AgentAction.Draft) = with(ui) {
            column().apply {
                line(label(size = 19, color = ink).apply {
                    id = R.id.pip_draft_subject
                    typeface = strong
                    text = note.subject
                    setPadding(dp(10), 0, dp(10), 0)
                    isAccessibilityHeading = true
                }, 0)
                line(body)
                val copy = button(R.string.pip_draft_copy, R.id.pip_draft_copy, 0xFFEDE8FB.toInt()).apply {
                    setTextColor(service.getColor(R.color.pip_iris))
                    setOnClickListener {
                        if (card !== this@Card) return@setOnClickListener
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
                        if (card !== this@Card) return@setOnClickListener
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
                val name = ui.title(if (draft == null) R.string.pip_answer_name else R.string.pip_draft_title, 15).apply {
                    setTextColor(service.getColor(R.color.pip_iris))
                    maxLines = 1
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                val portrait = ImageView(service).apply {
                    setImageResource(R.drawable.pip_idle)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = ui.shape(0xFFDFD6FC.toInt(), 17)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                this@Card.portrait = portrait
                val start = Gravity.CENTER_VERTICAL or Gravity.START
                addView(portrait, FrameLayout.LayoutParams(ui.dp(32), ui.dp(32), start).apply {
                    marginStart = ui.dp(12)
                })
                addView(name, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, start).apply {
                    marginStart = ui.dp(51)
                })
                if (!ui.compact) addView(View(service).apply {
                    background = ui.shape(0x30222136, 2)
                }, FrameLayout.LayoutParams(ui.dp(24), ui.dp(3), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                    marginStart = ui.dp(25)
                    topMargin = ui.dp(7)
                })
            }
            addView(handle, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            val closeLabel = if (draft == null) R.string.pip_answer_close else R.string.pip_draft_close
            addView(ui.iconButton(R.drawable.answer_close, closeLabel, 0, ui.ink).apply {
                id = R.id.pip_answer_close
                setOnClickListener { dismiss.run() }
            }, ui.dp(50), MATCH_PARENT)
        }

        private fun safeArea(minWidth: Int, minHeight: Int): InkBox? {
            val metrics = manager.currentWindowMetrics
            val area = metrics.bounds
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
            return safe
        }

        fun measure(): Boolean {
            val minWidth = ui.dp(160)
            val minimum = ui.dp(if (input == null) 81 else 134) + body.lineHeight
            val area = safeArea(minWidth, minimum) ?: return false
            if (area == viewport) return true
            val gap = ui.dp(4)
            val available = placement.maxWidth(area, minWidth, minimum, gap)
            val width = MeasureSpec.makeMeasureSpec(minOf(available, ui.dp(350)), MeasureSpec.AT_MOST)
            val preferred = if (draft == null) minOf(ui.dp(335), area.height / 2)
                else minOf(ui.dp(540), area.height * 4 / 5)
            val limit = maxOf(minimum, preferred)
            root.measure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            val target = placement.maxHeight(area, root.measuredWidth, minimum, gap)
            if (target < root.measuredHeight) root.measure(width, MeasureSpec.makeMeasureSpec(target, MeasureSpec.AT_MOST))
            val bounds = if (moved) area.fit(params.x, params.y, root.measuredWidth, root.measuredHeight)
                else placement.place(area, root.measuredWidth, root.measuredHeight, gap)
            params.x = bounds.left
            params.y = bounds.top
            params.width = bounds.width
            params.height = bounds.height
            viewport = area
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

        @SuppressLint("AccessibilityFocus")
        fun attach() {
            root.setOnApplyWindowInsetsListener { view, insets ->
                view.removeCallbacks(refresh)
                view.post(refresh)
                insets
            }
            manager.addView(root, params)
            if (ValueAnimator.areAnimatorsEnabled()) {
                root.alpha = 0f
                root.translationY = ui.dp(5).toFloat()
                root.animate().alpha(1f).translationY(0f).setDuration(155).start()
            }
            root.postDelayed(dismiss, timeout)
            // Only moves TalkBack's focus. Other users keep the app beneath in control.
            body.post { if (card === this) body.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
        }

        // Tapping Pip or Stop talking cuts the reply short.
        fun talking(on: Boolean, interrupt: () -> Unit) {
            if (card !== this || draft != null || quiet.isVisible == on) return
            quiet.isVisible = on
            quiet.setOnClickListener { if (card === this) interrupt() }
            portrait?.apply {
                setOnClickListener(if (on) View.OnClickListener { if (card === this@Card) interrupt() } else null)
                isClickable = on
            }
            viewport = null
            refresh.run()
        }

        fun detach() {
            root.removeCallbacks(dismiss)
            root.removeCallbacks(refresh)
            root.animate().cancel()
            if (editing && input != null) {
                editing = false
                service.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
            }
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
