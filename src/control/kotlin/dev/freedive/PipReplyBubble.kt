package dev.freedive

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.withClip
import androidx.core.graphics.withSave
import kotlin.math.roundToInt

// Lay the text out once. Only the mask and leading dot move during the reveal.
@SuppressLint("ViewConstructor")
internal class PipReplyBubble(
    ui: ControlViews,
    private val area: ScrollView,
    body: TextView,
    voice: Boolean,
    dismiss: Runnable,
    private val transcript: Boolean
) : LinearLayout(ui.context) {
    private val density = resources.displayMetrics.density
    private val night = context.getColor(R.color.pip_night)
    private val paper = if (voice) Color.WHITE else night
    private val border = if (voice) 0x26251e2b else 0x40ffffff
    private val ink = if (voice) night else Color.WHITE
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val mask = Path()
    private val bubble = RectF()
    private var radius = 0f
    private var progress = 1f
    private var animation: ValueAnimator? = null
    private val close = object : View(context) {
        override fun getAccessibilityClassName() = Button::class.java.name
    }.apply {
        id = R.id.pip_answer_close
        contentDescription = context.getString(R.string.pip_answer_close)
        filterTouchesWhenObscured = true
        setOnClickListener { dismiss.run() }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        body.setTextColor(ink)
        body.setPadding(ui.dp(16), ui.dp(11), ui.dp(16), ui.dp(11))
        area.isVerticalScrollBarEnabled = true
        // A growing transcript must remeasure even when the previous line still fits.
        area.addView(body, if (transcript) WRAP_CONTENT else LayoutParams.MATCH_PARENT, WRAP_CONTENT)
        addView(area, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 1f))
        addView(close, ui.dp(48), ui.dp(48))
        elevation = ui.dp(5).toFloat()
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(bubble.left.toInt(), bubble.top.toInt(),
                    bubble.right.toInt(), bubble.bottom.toInt(), radius)
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (transcript || !ValueAnimator.areAnimatorsEnabled() ||
            context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled) return
        progress = 0f
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            interpolator = DecelerateInterpolator(1.1f)
            duration = (310 + measuredWidth / density * .4f).roundToInt().toLong()
            addUpdateListener {
                progress = it.animatedFraction
                updateBubble()
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        animation = null
        progress = 1f
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        updateBubble()
    }

    private val seed get() = minOf(30f * density, area.width.toFloat(), area.height.toFloat())

    private fun updateBubble() {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val cy = area.top + area.height * .5f
        val grow = (progress / .76f).coerceAtMost(1f)
        val w = seed + (area.width - seed) * grow
        val h = seed + (area.height - seed) * grow
        val left = if (rtl) area.right - w else area.left.toFloat()
        radius = minOf(24f * density, h / 2, w / 2)
        bubble.set(left, cy - h / 2, left + w, cy + h / 2)
        invalidateOutline()
    }

    override fun dispatchDraw(canvas: Canvas) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val direction = if (rtl) -1 else 1
        val cy = bubble.centerY()
        val edge = if (rtl) bubble.left else bubble.right
        val pop = ((progress - .76f) / .24f).coerceIn(0f, 1f)
        val ease = pop * (2f - pop)
        paint.color = border
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density * 1.6f
        canvas.drawRoundRect(bubble, radius, radius, paint)
        paint.style = Paint.Style.FILL
        paint.color = paper
        canvas.drawRoundRect(bubble, radius, radius, paint)
        val dot = edge + direction * (-seed / 2 + (seed + close.width) / 2 * ease)
        val size = (5f + 8f * ease) * density
        canvas.withSave {
            if (progress < 1f) {
                mask.rewind()
                mask.addRoundRect(bubble, radius, radius, Path.Direction.CW)
                clipPath(mask)
                val cutoff = dot - direction * (size + 4f * density)
                if (rtl) clipRect(cutoff, 0f, width.toFloat(), height.toFloat())
                else clipRect(0f, 0f, cutoff, height.toFloat())
            }
            super.dispatchDraw(canvas)
        }

        // The trailing dot separates into the dismiss button.
        paint.color = border
        canvas.drawCircle(dot, cy, size + density, paint)
        paint.color = paper
        canvas.drawCircle(dot, cy, size, paint)
        if (pop < 1f) {
            canvas.withClip(mask) {
                paint.color = ink
                drawCircle(dot, cy, size, paint)
            }
        }
        if (pop > .5f) {
            paint.color = ink
            paint.alpha = ((pop * 2 - 1) * 220).roundToInt()
            paint.strokeWidth = 1.8f * density
            val arm = 4f * density
            canvas.drawLine(dot - arm, cy - arm, dot + arm, cy + arm, paint)
            canvas.drawLine(dot - arm, cy + arm, dot + arm, cy - arm, paint)
        }
    }
}
