package dev.freedive

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.doOnPreDraw
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import java.time.LocalTime

internal enum class ChatMode(val label: Int, val id: Int, val prompt: Int) {
    TEXT(R.string.chat_only, R.id.chat_mode_only, R.string.chat_text_prompt),
    WATCH(R.string.chat_watch, R.id.chat_mode_watch, R.string.chat_watch_prompt),
    BACKGROUND(R.string.chat_background, R.id.chat_mode_background, R.string.chat_background_prompt)
}

// Keep the composer anchored while the transcript scrolls and Android resizes the viewport.
internal class ChatHome(
    private val host: Activity,
    private val changeMode: (ChatMode) -> Unit,
    private val switch: (String?, Boolean) -> Unit,
    private val stop: () -> Unit
) {
    private val ui = ControlViews(host)
    private val modes = ChatModes(ui, changeMode)
    private val closeDisplay = ui.button(R.string.pip_display_close, R.id.pip_display_close, ui.ink).apply {
        visibility = View.GONE
        setTextColor(ui.mint)
        setCompoundDrawablesRelativeWithIntrinsicBounds(ui.icon(R.drawable.answer_close, ui.mint), null, null, null)
        compoundDrawablePadding = ui.dp(5)
        setOnClickListener {
            if (!host.isFinishing && !host.isDestroyed && host.hasPipPreview)
                host.closePipDisplay()
        }
    }
    private val greeting = ui.title(R.string.chat_help, if (ui.compact) 24 else 29)
    private val time = ui.label(size = 15, color = ui.mint)
    private val scroll = object : ScrollView(host) {
        var viewport = 0
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            viewport = MeasureSpec.getSize(heightMeasureSpec) - getChildAt(0).paddingBottom
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    private val feed = ui.column()
    private lateinit var intro: LinearLayout
    private val expanded = mutableSetOf<Long>()
    private lateinit var portrait: PipPortrait
    private lateinit var handle: ImageButton
    private var drawer: Dialog? = null
    private var empty = true
    private var typing = false
    private var last = -1L
    private var awaitingReply = false
    private var ticker: TextView? = null
    private val clock = object : Runnable {
        override fun run() {
            val label = ticker ?: return
            label.text = DateUtils.formatElapsedTime(ChatTasks.elapsed / 1000)
            label.postDelayed(this, 1000)
        }
    }

    private fun fit(width: Int = WRAP_CONTENT, height: Int = WRAP_CONTENT) =
        LinearLayout.LayoutParams(width, height)
    private fun stretch() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
    private fun horizontal() = LinearLayout(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
    }

    fun layout(model: Button, toggle: Button, summary: Button, compose: View, status: TextView, review: Button): View =
        with(ui) {
            val compactHeight = config.screenHeightDp < 560
            val margin = maxOf(dp(if (compact) 12 else 16), dp((config.screenWidthDp - 660) / 2))
            val header = horizontal().apply {
                addView(iconButton(R.drawable.chat_menu, R.string.chat_menu, ink).apply {
                    id = R.id.chat_menu
                    setOnClickListener { openDrawer() }
                })
                addView(iconButton(R.drawable.chat_new, R.string.chat_new, ink).apply {
                    id = R.id.chat_new
                    setOnClickListener { switch(null, false) }
                })
                model.apply {
                    background = ripple(card, 24)
                    compoundDrawablePadding = dp(4)
                    setPadding(dp(14), 0, dp(12), 0)
                }
                addView(FrameLayout(host).apply {
                    addView(model, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
                }, stretch())
                handle = iconButton(R.drawable.pip_access, R.string.control_show, ink).apply {
                    setOnClickListener { toggle.performClick() }
                    isVisible = false
                }
                addView(handle)
                addView(iconButton(R.drawable.pip_gear, R.string.pip_settings, card).apply {
                    id = R.id.pip_settings
                    setOnClickListener { host.startActivity(Intent(host, PipSettings::class.java)) }
                })
            }
            val short = config.screenHeightDp < 730
            val largeText = config.fontScale > 1.5f
            val portraitHeight = dp(if (short || largeText) 162 else 214)
            portrait = PipPortrait(host, scene = false)
            val welcome = column().apply {
                gravity = Gravity.CENTER
                time.typeface = strong
                time.gravity = Gravity.CENTER
                line(time, 0)
                greeting.gravity = Gravity.CENTER
                line(greeting, 3)
                line(label(R.string.chat_private_hint, 14).apply {
                    id = R.id.chat_private
                    gravity = Gravity.CENTER
                    setPadding(dp(14), dp(4), dp(14), dp(4))
                }, 8)
                addView(toggle, fit().apply { topMargin = dp(18) })
            }
            intro = object : LinearLayout(host) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    // Fit Pip above the greeting even when a long answer makes the page scroll.
                    measureChild(welcome, widthMeasureSpec, MeasureSpec.UNSPECIFIED)
                    val room = minOf(if (typing) dp(156) else portraitHeight, scroll.viewport - welcome.measuredHeight)
                    portrait.layoutParams.height = if (!compactHeight && room >= dp(74)) room else 0
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                }
            }.apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(portrait, fit(MATCH_PARENT, portraitHeight))
                line(welcome, 0)
            }
            scroll.apply {
                id = R.id.chat_history
                isFillViewport = true
                isVerticalScrollBarEnabled = false
                isFocusableInTouchMode = true
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
                addView(column().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(3), 0, dp(3), dp(10))
                    addView(intro, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
                    line(feed, 0)
                    line(status)
                    line(review)
                })
            }
            val latest = Runnable { follow() }
            column().apply {
                setBackgroundColor(ink)
                setPadding(margin, dp(6), margin, dp(1))
                post { requestApplyInsets() }
                line(header, 0)
                addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
                addView(closeDisplay, fit().apply { gravity = Gravity.CENTER_HORIZONTAL })
                line(modes, 2)
                line(compose, 10)
                line(summary, 1)
                setOnApplyWindowInsetsListener { view, insets ->
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or
                        WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                    val ime = insets.isVisible(WindowInsets.Type.ime())
                    view.setPadding(bars.left + margin, bars.top + dp(6), bars.right + margin,
                        bars.bottom + if (ime) dp(8) else dp(1))
                    if (typing != ime) {
                        typing = ime
                        closeDisplay.isVisible = !ime && host.hasPipPreview
                        if (nearEnd()) view.post(latest)
                    }
                    val height = host.windowManager.currentWindowMetrics.bounds.height() - bars.top - bars.bottom
                    header.isVisible = height >= dp(230)
                    summary.isVisible = !ime
                    modes.isVisible = height >= dp(280)
                    time.isVisible = !ime && (!largeText || !short)
                    greeting.isVisible = !ime
                    intro.findViewById<View>(R.id.chat_private).isVisible = !ime && ChatTasks.privateMode
                    toggle.isVisible = !ime
                    insets
                }
            }
        }

    private fun tick() {
        ticker?.removeCallbacks(clock)
        clock.run()
    }

    fun pause() { ticker?.removeCallbacks(clock) }

    fun listening(active: Boolean) {
        if (active && empty) portrait.greet(R.drawable.pip_listening, hold = true)
        if (!active) portrait.rest()
    }

    fun dispose() {
        pause()
        drawer?.dismiss()
    }

    fun refresh(mode: ChatMode) = with(ui) {
        val privateChat = ChatTasks.privateMode
        closeDisplay.isVisible = !typing && host.hasPipPreview
        closeDisplay.setText(if (ChatTasks.active && mode == ChatMode.BACKGROUND)
            R.string.pip_display_end else R.string.pip_display_close)
        val toggle = intro.findViewById<Button>(R.id.control_toggle)
        handle.contentDescription = toggle.contentDescription ?: toggle.text
        handle.setImageDrawable(toggle.compoundDrawablesRelative.first()?.constantState?.newDrawable())
        intro.findViewById<View>(R.id.chat_private).isVisible = privateChat && !typing
        time.setText(if (privateChat) R.string.chat_private else when (LocalTime.now().hour) {
            in 5..11 -> R.string.chat_morning
            in 12..17 -> R.string.chat_afternoon
            else -> R.string.chat_evening
        })
        greeting.setText(if (mode == ChatMode.TEXT) R.string.chat_welcome else R.string.chat_help)
        if (modes.select(mode) && empty && !typing) {
            portrait.greet(when (mode) {
                ChatMode.TEXT -> R.drawable.pip_listening
                ChatMode.WATCH -> R.drawable.pip_done
                ChatMode.BACKGROUND -> R.drawable.pip_working
            })
        }
    }

    private fun nearEnd() = scroll.getChildAt(0).height - scroll.height - scroll.scrollY < ui.dp(96)

    fun follow() {
        scroll.doOnPreDraw { scroll.scrollTo(0, scroll.getChildAt(0).height) }
    }

    fun render(draft: String? = null) = with(ui) {
        val pending = ChatTasks.pending
        val rows = ChatTasks.messages + listOfNotNull(pending)
        val instant = rows.lastOrNull()?.time
        val tail = nearEnd() || last != instant
        val incoming = awaitingReply && tail && host.hasWindowFocus()
        awaitingReply = pending != null || draft != null
        last = instant ?: -1L
        empty = rows.isEmpty() && draft == null
        intro.isVisible = empty
        handle.visibility = when {
            !empty -> View.VISIBLE
            config.screenWidthDp >= 400 || compact && config.screenWidthDp >= 360 -> View.INVISIBLE
            else -> View.GONE
        }
        pause()
        ticker = null
        feed.removeAllViews()
        var previous = 0L
        for (row in rows) {
            if (row.time - previous > 15 * DateUtils.MINUTE_IN_MILLIS) {
                feed.line(label(size = 12).apply {
                    gravity = Gravity.CENTER
                    text = stamp(row.time)
                }, 16)
            }
            previous = row.time
            bubble(row.question, true)
            if (row.phone) feed.line(task(row), 10)
            if (row.reply.isNotBlank()) {
                val reply = bubble(row.reply, false, row.status)
                if (incoming && row === rows.last() && pending == null) reply.arrive()
            }
        }
        if (draft != null) bubble(draft, true).arrive()
        tick()
        if (tail || draft != null) follow()
    }

    private fun stamp(whenMs: Long): String {
        val extra = if (DateUtils.isToday(whenMs)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
        return DateUtils.formatDateTime(host, whenMs, DateUtils.FORMAT_SHOW_TIME or extra)
    }

    private fun bubble(body: String, mine: Boolean, status: ExchangeStatus? = null) = with(ui) {
        val row = horizontal().apply {
            gravity = if (mine) Gravity.END else Gravity.START or Gravity.TOP
            if (mine) {
                setPadding(dp(36), 0, 0, 0)
            } else {
                setPadding(0, 0, dp(8), 0)
                addView(ImageView(host).apply {
                    setImageResource(when (status) {
                        ExchangeStatus.COMPLETE -> R.drawable.pip_done
                        ExchangeStatus.BLOCKED, ExchangeStatus.UNVERIFIED -> R.drawable.pip_thinking
                        ExchangeStatus.INTERRUPTED -> R.drawable.pip_paused
                        else -> R.drawable.pip_idle
                    })
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, fit(dp(32), dp(32)).apply {
                    marginEnd = dp(7)
                    topMargin = dp(6)
                })
            }
            addView(label(size = 16, color = primaryText).apply {
                text = body
                setPadding(dp(15), dp(11), dp(15), dp(11))
                setTextIsSelectable(true)
                setLineSpacing(dp(3).toFloat(), 1f)
                val fill = if (mine && dark) 0xFF593947.toInt() else if (mine) surface else card
                background = shape(fill).apply {
                    val short = if (mine == (config.layoutDirection == View.LAYOUT_DIRECTION_LTR)) 2 else 0
                    cornerRadii = FloatArray(8) { dp(if (it == short || it == short + 1) 7 else 21).toFloat() }
                }
            })
        }
        feed.line(row, if (mine) 15 else 9)
        row
    }

    private fun task(turn: ChatMessage): View = with(ui) {
        val state = when (turn.status) {
            null -> R.string.chat_running
            ExchangeStatus.COMPLETE -> R.string.chat_done
            ExchangeStatus.REPLIED -> R.string.chat_replied
            ExchangeStatus.INTERRUPTED -> R.string.chat_stopped
            ExchangeStatus.BLOCKED -> R.string.chat_blocked
            ExchangeStatus.UNVERIFIED -> R.string.chat_unverified
        }
        val color = when (turn.status) {
            ExchangeStatus.COMPLETE -> host.getColor(if (dark) R.color.pip_night_success else R.color.pip_success)
            ExchangeStatus.BLOCKED, ExchangeStatus.UNVERIFIED -> rose
            ExchangeStatus.INTERRUPTED -> muted
            else -> mint
        }
        val details = turn.time in expanded
        val disclosure = if (turn.steps.isEmpty()) null else
            button(if (details) R.string.chat_collapse else R.string.chat_steps, R.id.chat_steps, card).apply {
                setTextColor(mint)
                textSize = 14f
                compoundDrawablePadding = dp(3)
                setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                    icon(if (details) R.drawable.model_collapse else R.drawable.model_expand, mint), null)
                setOnClickListener {
                    if (!expanded.add(turn.time)) expanded.remove(turn.time)
                    render()
                }
            }
        val inline = !compact && disclosure != null && turn.status != ExchangeStatus.UNVERIFIED
        column().apply {
            background = shape(card, 19).apply { setStroke(dp(1), stroke) }
            setPadding(dp(14), dp(if (inline) 1 else 13), dp(12), dp(10))
            line(horizontal().apply {
                if (turn.status == ExchangeStatus.COMPLETE) {
                    addView(ImageView(host).apply {
                        setImageDrawable(icon(R.drawable.chat_checked, color))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, fit(dp(19), dp(19)))
                } else addView(View(host).apply { background = shape(color, 5) }, fit(dp(9), dp(9)))
                addView(label(state, 15, color).apply { typeface = strong }, stretch().apply { marginStart = dp(7) })
                addView(label(size = 13).apply {
                    if (turn.status == null) ticker = this else text = DateUtils.formatElapsedTime(turn.duration / 1000)
                }, fit().apply { marginEnd = dp(8) })
                if (inline) addView(disclosure)
            }, 0)
            val steps = if (details) turn.steps else turn.steps.takeLast(1)
            for ((i, step) in steps.withIndex()) line(label(size = 14).apply {
                setPadding(dp(3), 0, 0, 0)
                text = if (details) "${i + 1}.  $step" else step
            }, if (inline && i == 0) 0 else 6)
            val controls = horizontal()
            if (turn.status == null) controls.addView(button(R.string.stop, color = card).apply {
                setTextColor(rose)
                setOnClickListener { stop() }
            })
            val display = ControlService.connected?.background?.takeIf { it.handoff == turn.time }
            val takeover = display?.let {
                val name = if (turn.status == null) R.string.pip_display_takeover else R.string.pip_display_open_here
                button(name, R.id.pip_take_over).apply {
                    setPadding(dp(14), dp(8), dp(14), dp(8))
                    contentDescription = host.getString(R.string.pip_display_handoff_detail)
                    setOnClickListener { display.takeOver() }
                }
            }
            if (takeover != null && !compact) controls.addView(takeover)
            if (!inline && disclosure != null) {
                controls.addView(View(host), LinearLayout.LayoutParams(0, 1, 1f))
                controls.addView(disclosure)
            }
            if (controls.isNotEmpty()) line(controls, 5)
            if (takeover != null && compact) line(takeover, 4)
        }
    }

    private fun openDrawer() = with(ui) {
        val sheet = Dialog(host)
        drawer = sheet
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val results = column()
        val search = field(R.string.chat_search, R.id.chat_search).apply {
            background = shape(card, 26)
            compoundDrawablePadding = dp(8)
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon(R.drawable.chat_search, muted), null, null, null)
        }
        fun populate(query: String) {
            results.removeAllViews()
            val matches = ChatTasks.history.filter { chat ->
                chat.messages.any { it.question.contains(query, true) || it.reply.contains(query, true) }
            }
            if (matches.isEmpty()) results.line(label(
                if (query.isEmpty()) R.string.chat_empty else R.string.chat_no_results, 14), 10)
            for (chat in matches) {
                results.line(horizontal().apply {
                    addView(button(R.string.chat_history, color = ink).apply {
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        text = chat.title
                        typeface = font
                        setTextColor(primaryText)
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        setOnClickListener {
                            sheet.dismiss()
                            switch(chat.id, false)
                        }
                    }, stretch())
                    addView(iconButton(R.drawable.chat_delete, R.string.chat_delete, ink, muted).apply {
                        isEnabled = !ChatTasks.active
                        contentDescription = host.getString(R.string.chat_delete) + " " + chat.title
                        setOnClickListener {
                            AlertDialog.Builder(host).setTitle(R.string.chat_delete)
                                .setMessage(R.string.chat_delete_prompt)
                                .setPositiveButton(R.string.chat_delete_action) { _, _ ->
                                    ChatTasks.delete(chat.id)
                                    populate(search.text.toString())
                                }.setNegativeButton(android.R.string.cancel, null).show()
                        }
                    })
                }, 0)
            }
        }
        fun link(name: Int, glyph: Int, action: () -> Unit) = button(name, color = ink).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setTextColor(primaryText)
            compoundDrawablePadding = dp(12)
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon(glyph, muted), null, null, null)
            setOnClickListener {
                sheet.dismiss()
                action()
            }
        }
        val body = column().apply {
            line(horizontal().apply {
                addView(ImageView(host).apply {
                    setImageResource(R.drawable.pip_idle)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, fit(dp(40), dp(40)).apply { marginEnd = dp(8) })
                addView(title(R.string.control_name, 24), stretch())
                addView(iconButton(R.drawable.answer_close, android.R.string.cancel, ink).apply {
                    setOnClickListener { sheet.dismiss() }
                })
            }, 0)
            val shortcuts = column().apply {
                line(link(R.string.chat_new, R.drawable.chat_new) { switch(null, false) }, 0)
                line(link(R.string.chat_private, R.drawable.chat_private) { switch(null, true) }, 0)
                line(link(R.string.live_sessions, R.drawable.pip_mic) {
                    host.startActivity(Intent(host, LiveSettings::class.java))
                }.apply { isEnabled = !ChatTasks.active }, 0)
                line(link(R.string.pip_skills, R.drawable.chat_star) {
                    host.startActivity(Intent(host, PipSkills::class.java))
                }, 0)
            }
            search.doAfterTextChanged {
                shortcuts.isVisible = it.isNullOrEmpty()
                populate(it.toString().trim())
            }
            line(search)
            addView(ScrollView(host).apply {
                isFocusableInTouchMode = true
                addView(column().apply {
                    line(shortcuts)
                    section(R.string.chat_history)
                    line(results, 2)
                })
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            line(link(R.string.pip_settings, R.drawable.pip_gear) {
                host.startActivity(Intent(host, PipSettings::class.java))
            }, 0)
            line(label(R.string.chat_local_history, 12).apply { gravity = Gravity.CENTER }, 0)
            setBackgroundColor(ink)
            setPadding(dp(16), dp(10), dp(16), dp(16))
            isFocusableInTouchMode = true
            requestFocus()
        }
        populate("")
        sheet.setContentView(body)
        sheet.setCanceledOnTouchOutside(true)
        sheet.show()
        sheet.window?.apply {
            setBackgroundDrawable(ink.toDrawable())
            setGravity(Gravity.START)
            setLayout(minOf(dp(364), dp(config.screenWidthDp * 9 / 10)), MATCH_PARENT)
        }
    }
}

@android.annotation.SuppressLint("ViewConstructor")
internal class ChatModes(private val ui: ControlViews, choose: (ChatMode) -> Unit) : LinearLayout(ui.context) {
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (ui.dark) 0xFF593947.toInt() else Color.WHITE }
    private val from = RectF()
    private val bounds = RectF()
    private val inset = ui.dp(4)
    private var selected: ChatMode? = null
    private var travel: ValueAnimator? = null

    init {
        isBaselineAligned = false
        background = ui.shape(if (ui.dark) ui.card else 0xFFF6ECEB.toInt(), 28)
        setPadding(inset, inset, inset, inset)
        setWillNotDraw(false)
        val shortLabels = ui.config.screenWidthDp < 380 && ui.config.fontScale > 1.55f
        for (mode in ChatMode.entries) {
            val option = ui.button(mode.label, mode.id, Color.TRANSPARENT).apply {
                if (shortLabels && mode == ChatMode.WATCH) {
                    contentDescription = text
                    setText(R.string.chat_watch_short)
                }
                textSize = if (ui.compact) 12f else 14f
                val edge = ui.dp(if (shortLabels) 3 else 5)
                setPadding(edge, ui.dp(6), edge, ui.dp(6))
                if (ui.config.screenWidthDp in 374..540 && ui.config.fontScale <= 1.1f) {
                    val glyph = when (mode) {
                        ChatMode.TEXT -> R.drawable.model_chat
                        ChatMode.WATCH -> R.drawable.chat_watch
                        ChatMode.BACKGROUND -> R.drawable.chat_workspace
                    }
                    val symbol = ui.icon(glyph).apply { setBounds(0, 0, ui.dp(17), ui.dp(17)) }
                    setCompoundDrawablesRelative(symbol, null, null, null)
                    compoundDrawablePadding = ui.dp(4)
                    setPadding(ui.dp(11), ui.dp(6), ui.dp(9), ui.dp(6))
                }
                setOnClickListener { choose(mode) }
            }
            val weight = if (ui.compact) {
                val label = option.paint.measureText(option.text.toString())
                maxOf(option.minWidth.toFloat(), label + option.paddingLeft + option.paddingRight)
            } else when (mode) {
                ChatMode.TEXT -> .8f
                ChatMode.WATCH -> 1f
                ChatMode.BACKGROUND -> 1.2f
            }
            addView(option, LayoutParams(0, MATCH_PARENT, weight))
        }
    }

    fun select(mode: ChatMode): Boolean {
        for (choice in ChatMode.entries) {
            val button = getChildAt(choice.ordinal) as Button
            button.isEnabled = !ChatTasks.active
            if (selected == mode) continue
            val active = choice == mode
            button.isSelected = active
            button.typeface = if (active) ui.strong else ui.font
            button.setTextColor(if (active) ui.mint else ui.muted)
            button.compoundDrawablesRelative.first()?.setTint(button.currentTextColor)
        }
        if (selected == mode) return false
        val animate = selected != null && isShown && !bounds.isEmpty
        selected = mode
        travel?.cancel()
        if (animate && ValueAnimator.areAnimatorsEnabled()) {
            from.set(bounds)
            travel = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 220
                addUpdateListener { invalidate() }
                start()
            }
        }
        invalidate()
        return animate
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val target = getChildAt(selected?.ordinal ?: return)
        val t = travel?.takeIf { it.isRunning }?.animatedFraction ?: 1f
        bounds.set(from.left + t * (target.left - from.left), inset.toFloat(),
            from.right + t * (target.right - from.right), (height - inset).toFloat())
        val radius = bounds.height() / 2f
        canvas.drawRoundRect(bounds, radius, radius, pill)
    }

    override fun onDetachedFromWindow() {
        travel?.cancel()
        super.onDetachedFromWindow()
    }
}
