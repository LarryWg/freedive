package dev.freedive

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.SystemClock
import android.text.StaticLayout
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class PillColors(
    val background: Int, val stroke: Int, val text: Int, val hint: Int, val accent: Int
)

// Consume the whole gesture, even if stopping replaces the controls under the finger.
@SuppressLint("AppCompatCustomView")
internal class StopButton(context: Context) : ImageButton(context) {
    init {
        background = null
        setPadding(0, 0, 0, 0)
        filterTouchesWhenObscured = true
        setImageResource(R.drawable.pill_record_stop)
    }

    override fun performClick() = super.performClick()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && isEnabled) performClick()
        return true
    }
}

internal fun LinearLayout.pillSurface(compact: Boolean = false, palette: PillColors? = null) {
    val density = resources.displayMetrics.density
    val side = if (compact) (10 * density).roundToInt() else 0
    val inset = if (compact) (8 * density).roundToInt() else (2 * density).roundToInt()
    val stops = palette?.let { intArrayOf(it.background, it.background) }
        ?: intArrayOf(0xFF302E47.toInt(), context.getColor(R.color.pip_night))
    val glass = GradientDrawable(GradientDrawable.Orientation.TL_BR, stops).apply {
        cornerRadius = 24 * density
        setStroke((0.8f * density).roundToInt().coerceAtLeast(1), palette?.stroke ?: context.getColor(R.color.pip_night_stroke))
    }
    background = InsetDrawable(glass, side, inset, side, inset)
    setPadding(0, 0, 0, 0)
    gravity = Gravity.CENTER_VERTICAL
    elevation = 3 * density
    isBaselineAligned = false
}

internal fun TextView.pillText(palette: PillColors? = null) {
    val density = resources.displayMetrics.density
    isSingleLine = true
    textSize = 14f
    typeface = Typeface.create(resources.getFont(R.font.pip_sans), 570, false)
    setTextColor(palette?.text ?: 0xFFFCFAF7.toInt())
    setHintTextColor(palette?.hint ?: context.getColor(R.color.pip_night_muted))
    gravity = Gravity.CENTER_VERTICAL or Gravity.START
    background = null
    minHeight = (48 * density).roundToInt()
    val vertical = (10 * density).roundToInt()
    setPaddingRelative((14 * density).roundToInt(), vertical, 0, vertical)
}

internal fun TextView.traceSpeechFeedback(stage: String) {
    if (!BuildConfig.DEBUG || !isAttachedToWindow || !isHardwareAccelerated) return
    val label = text
    viewTreeObserver.registerFrameCommitCallback {
        if (isShown && text == label) PipTiming.mark(stage)
    }
}

// Show progress without putting a partial transcript in the editor.
internal class VoicePill @JvmOverloads constructor(
    context: Context, private val palette: PillColors? = null, private val partner: PipButton? = null,
    private val embedded: Boolean = partner != null
) : LinearLayout(context), LocalVoice.Feedback {
    private enum class Stage { STARTING, TALK, LISTENING, FINISHING }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private val narrow = partner != null && resources.configuration.run {
        screenWidthDp < 380 && fontScale > 1.25f || fontScale > 1.6f
    }
    @SuppressLint("AppCompatCustomView")
    private val message = object : TextView(context) {
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_CLICK, context.getString(R.string.pill_type)))
        }

        override fun onPreDraw(): Boolean {
            val draw = super.onPreDraw()
            // TextView normally scrolls back to the first word before drawing.
            if (embedded) scrollTo(0, (layout.height + paddingTop + paddingBottom - height).coerceAtLeast(0))
            return draw
        }
    }.apply {
        id = R.id.pill_message
        pillText(palette)
        isSingleLine = false
        if (embedded) {
            includeFontPadding = false
            setPaddingRelative(dp(if (narrow) 16 else 10), dp(4), 0, dp(4))
            val lines = if (narrow) 3 else 2
            // The system font used for Chinese can be taller than Pip's Latin typeface.
            val sample = context.getString(R.string.pill_starting)
            val measured = StaticLayout.Builder.obtain(sample, 0, sample.length, paint, dp(600))
                .setIncludePad(false).setUseLineSpacingFromFallbacks(true).build()
            val row = maxOf(lineHeight, measured.height)
            setHeight(maxOf(dp(48), row * lines + paddingTop + paddingBottom))
        } else {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        isSaveEnabled = false
        filterTouchesWhenObscured = true
        setOnClickListener { type() }
    }
    private val prefix = TextView(context).apply {
        pillText(palette)
        if (embedded) {
            textSize = 12f
            setTextColor(palette?.accent ?: Color.WHITE)
            setPaddingRelative(dp(if (narrow) 14 else 6), 0, 0, 0)
        }
        visibility = GONE
        filterTouchesWhenObscured = true
        setOnClickListener { type() }
    }
    // Keep Stop in one place as the label changes, including at large text sizes.
    private val expandedWidth = run {
        fun labelWidth(id: Int) = message.paint.measureText(context.getString(id)).roundToInt()
        val widest = maxOf(labelWidth(R.string.pill_starting) + dp(20), labelWidth(R.string.pill_finishing),
            labelWidth(R.string.pill_talk) + dp(20))
        maxOf(dp(240), widest + message.paddingStart + dp(52))
    }
    private val meter = VoiceMeter(context, palette?.accent ?: Color.WHITE).apply { id = R.id.pill_meter }
    private val stop = StopButton(context).apply {
        id = R.id.pill_stop
        contentDescription = context.getString(R.string.pill_stop)
        setOnClickListener { cancel() }
    }
    private val logo = if (embedded) partner else PipButton(context).apply {
        id = R.id.pill_logo
        mood = PipMood.LISTENING
        contentDescription = context.getString(R.string.pill_type)
        filterTouchesWhenObscured = true
        setOnClickListener { type() }
    }
    private val settings = ImageButton(context).apply {
        id = R.id.pill_options
        contentDescription = context.getString(R.string.pill_options)
        setImageResource(R.drawable.pill_options)
        background = InsetDrawable(GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(palette?.background ?: context.getColor(R.color.pip_night_surface))
            if (palette != null) setStroke(dp(1), palette.stroke)
        }, dp(12))
        if (palette != null) setColorFilter(palette.hint)
        setPadding(0, 0, 0, 0)
        filterTouchesWhenObscured = true
        setOnClickListener { options?.invoke() }
    }
    private val mascot = if (embedded) null else FrameLayout(context).apply {
        addView(logo, FrameLayout.LayoutParams(dp(70), dp(48), Gravity.CENTER))
        addView(settings, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END))
    }
    private val capsule = LinearLayout(context).apply {
        if (embedded) {
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            if (!narrow) addView(meter, LayoutParams(dp(24), dp(28)).apply { marginStart = dp(15) })
            settings.background = null
        }
        addView(prefix, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(message, LayoutParams(0, WRAP_CONTENT, 1f))
        if (!embedded) addView(meter, dp(20), dp(24))
        else addView(settings, dp(48), dp(48))
        addView(stop, dp(48), dp(48))
    }
    private var liveLabel: String? = null
    private var finishingLabel: String? = null
    private var sessionWidth = expandedWidth
    private val fold = Runnable {
        if (!message.isPressed && !stop.isPressed && !message.isAccessibilityFocused) {
            message.text = liveLabel ?: context.getString(R.string.pill_listening)
            display(Stage.LISTENING)
        }
    }
    var type: () -> Unit = {}
    var cancel: () -> Unit = {}
    var options: (() -> Unit)? = null
    var resized: () -> Unit = {}
    var preferredWidth = expandedWidth
        private set

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipChildren = false
        visibility = GONE
        importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        if (mascot != null) addView(mascot, dp(144), dp(48))
        addView(capsule, MATCH_PARENT, WRAP_CONTENT)
    }

    fun afterStopIsVisible(start: () -> Unit, unavailable: () -> Unit) {
        val observer = viewTreeObserver
        val listener = object : ViewTreeObserver.OnPreDrawListener, OnAttachStateChangeListener {
            private fun remove() {
                (if (observer.isAlive) observer else viewTreeObserver).removeOnPreDrawListener(this)
                removeOnAttachStateChangeListener(this)
            }

            override fun onPreDraw(): Boolean {
                remove()
                post {
                    if (isShown && stop.isShown && stop.width > 0) start() else unavailable()
                }
                return true
            }

            override fun onViewAttachedToWindow(view: View) = Unit

            override fun onViewDetachedFromWindow(view: View) = remove()
        }
        addOnAttachStateChangeListener(listener)
        observer.addOnPreDrawListener(listener)
    }

    fun begin(live: String? = null, starting: String? = null, finishing: String? = null) {
        reset()
        liveLabel = live
        finishingLabel = finishing
        visibility = VISIBLE
        if (!embedded) message.textSize = 14f
        val label = listOfNotNull(live, starting, finishing).maxOfOrNull { message.paint.measureText(it) } ?: 0f
        sessionWidth = maxOf(expandedWidth, minOf(dp(300), label.roundToInt() + dp(86)))
        message.text = starting ?: context.getString(R.string.pill_starting)
        display(Stage.STARTING)
    }

    override fun ready() {
        partner?.mood = PipMood.LISTENING
        message.text = liveLabel ?: context.getString(R.string.pill_talk)
        display(Stage.TALK)
        message.traceSpeechFeedback("listening_commit")
        postDelayed(fold, 1000)
    }

    override fun speechStarted() {
        meter.speech = true
    }

    override fun level(rmsDb: Float) {
        val strength = if (rmsDb.isFinite()) ((rmsDb + 2f) / 12f).coerceIn(0f, 1f) else 0f
        meter.strength = strength
        logo?.level = strength
    }

    fun endLive() {
        liveLabel = null
        finishingLabel = null
        if (prefix.visibility == VISIBLE) {
            prefix.visibility = GONE
            resetPadding()
        }
    }

    fun partial(text: String, mode: String? = null) {
        removeCallbacks(fold)
        if (meter.visibility == GONE) display(Stage.TALK)
        if (!embedded && message.ellipsize == TextUtils.TruncateAt.END) {
            if (resources.configuration.fontScale > 1.2f) {
                // Keep the newest words in view, including corrections.
                message.ellipsize = null
                message.gravity = Gravity.BOTTOM or Gravity.START
            } else {
                message.isSingleLine = true
                message.ellipsize = TextUtils.TruncateAt.START
            }
        }
        if (mode != null && prefix.visibility != VISIBLE) {
            prefix.text = mode
            prefix.visibility = VISIBLE
            message.setPaddingRelative(dp(4), message.paddingTop, 0, message.paddingBottom)
        }
        message.text = text
    }

    override fun processing() {
        removeCallbacks(fold)
        partner?.mood = PipMood.THINKING
        message.text = finishingLabel ?: context.getString(R.string.pill_finishing)
        display(Stage.FINISHING)
        message.traceSpeechFeedback("finishing_commit")
    }

    private fun resetPadding() {
        val left = if (!embedded) 14 else if (narrow) 16 else 10
        message.setPaddingRelative(dp(left), message.paddingTop, 0, message.paddingBottom)
    }

    private fun display(stage: Stage) {
        if (!embedded && message.ellipsize != TextUtils.TruncateAt.END) {
            prefix.visibility = GONE
            message.isSingleLine = false
            message.maxLines = 2
            message.ellipsize = TextUtils.TruncateAt.END
            message.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            message.scrollTo(0, 0)
        }
        val starting = stage == Stage.STARTING
        val compact = stage == Stage.LISTENING
        val showLogo = stage == Stage.TALK || compact
        settings.visibility = if (options != null) VISIBLE else GONE
        meter.spinner = starting || embedded && stage == Stage.FINISHING
        if (embedded) {
            prefix.visibility = GONE
            if (starting && partner != null) capsule.pillSurface(palette = palette)
            resetPadding()
            if (starting || stage == Stage.FINISHING) resized()
            return
        }
        val mascot = checkNotNull(mascot)
        val entering = showLogo && mascot.visibility != VISIBLE
        mascot.visibility = if (showLogo) VISIBLE else GONE
        meter.visibility = if (starting || stage == Stage.TALK) VISIBLE else GONE
        if (starting || stage == Stage.TALK) meter.invalidate()
        stop.setImageResource(R.drawable.pill_stop)
        stop.scaleType = ImageView.ScaleType.FIT_CENTER
        // Keep 48 dp touch targets around the smaller visible listening control.
        capsule.pillSurface(compact, palette)
        message.textSize = if (compact) 12f else 14f
        message.setPaddingRelative(dp(if (compact) 21 else 14), dp(10), 0, dp(10))
        if (compact) {
            stop.setPadding(dp(16), dp(16), dp(16), dp(16))
        } else {
            stop.setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        preferredWidth = if (compact) {
            maxOf(message.paint.measureText(message.text.toString()).roundToInt() + dp(71), dp(144))
        } else sessionWidth
        if (entering && ValueAnimator.areAnimatorsEnabled()) {
            mascot.alpha = 0f
            mascot.animate().alpha(1f).setDuration(145).start()
        }
        resized()
    }

    fun reset() {
        endLive()
        removeCallbacks(fold)
        mascot?.animate()?.cancel()
        mascot?.alpha = 1f
        if (visibility == VISIBLE) partner?.mood = PipMood.IDLE
        logo?.level = 0f
        meter.reset()
        message.text = ""
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        reset()
        super.onDetachedFromWindow()
    }
}

private class VoiceMeter @JvmOverloads constructor(context: Context, tint: Int = Color.WHITE) : View(context) {
    var spinner = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    var speech = false
        set(value) {
            field = value
            invalidate()
        }
    private val unit = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2 * unit
        color = tint
    }
    private val heights = floatArrayOf(3f, 6f, 9f, 6f, 3f)
    private val redraw = Runnable { invalidate() }
    private var sampled = 0L
    private var amplitude = 0f
    var strength = 0f
        set(value) {
            field = value
            sampled = SystemClock.uptimeMillis()
            if (value > amplitude) invalidate()
        }

    fun reset() {
        removeCallbacks(redraw)
        speech = false
        strength = 0f
        amplitude = 0f
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate() else removeCallbacks(redraw)
    }

    override fun onDraw(canvas: Canvas) {
        removeCallbacks(redraw)
        val animate = ValueAnimator.areAnimatorsEnabled() && isShown && windowVisibility == VISIBLE
        val now = SystemClock.uptimeMillis()
        canvas.translate(width / 2f, height / 2f)
        if (spinner) {
            val step = if (animate) (now / 75L % 12).toInt() else 0
            canvas.rotate(step * 30f)
            repeat(12) {
                paint.alpha = 40 + it * 15
                canvas.drawLine(0f, 4 * unit, 0f, 6.5f * unit, paint)
                canvas.rotate(30f)
            }
            if (animate) postDelayed(redraw, 75)
        } else {
            // Some recognizers only report the start of speech, without audio levels.
            val peak = strength * (1f - (now - sampled) / 320f).coerceIn(0f, 1f)
            val target = maxOf(peak, if (speech) .34f else 0f)
            amplitude += (target - amplitude) * if (target > amplitude) .6f else .23f
            val phase = if (animate) (now % 840) * .00748f else 0f
            paint.alpha = 255
            heights.forEachIndexed { index, height ->
                val x = (index - 2f) * 4.2f * unit
                val wave = if (animate) .74f + .26f * sin(phase + index * 1.5f) else .7f
                val h = (.65f + height * (.22f + if (animate) amplitude else 0f) * wave) * unit
                canvas.drawLine(x, -h, x, h, paint)
            }
            if (animate) postDelayed(redraw, if (amplitude > .02f) 34L else 68L)
        }
    }
}
