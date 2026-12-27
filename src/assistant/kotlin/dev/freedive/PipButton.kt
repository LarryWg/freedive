package dev.freedive

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.ImageButton
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class PipMood(val art: Int, val accent: Int) {
    IDLE(R.drawable.pip_button_idle, 0xFFFF8B59.toInt()),
    LISTENING(R.drawable.pip_listening, 0xFFEB527B.toInt()),
    SPEAKING(R.drawable.pip_voice_face, 0xFF42B9AE.toInt()),
    THINKING(R.drawable.pip_thinking, 0xFF52396F.toInt()),
    WORKING(R.drawable.pip_working, 0xFF4E96F9.toInt()),
    PAUSED(R.drawable.pip_paused, 0xFFF6A722.toInt()),
    ERROR(R.drawable.pip_error, 0xFFE63B56.toInt()),
    DONE(R.drawable.pip_done, 0xFF18BE8A.toInt())
}

@SuppressLint("AppCompatCustomView")
internal class PipButton(context: Context) : ImageButton(context) {
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var shade: Shader? = null
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var tracking = false
    private val hold = Runnable {
        if (tracking && !dragging && isShown && performLongClick()) {
            tracking = false
            isPressed = false
        }
    }
    private var since = SystemClock.uptimeMillis()
    private var sampled = 0L
    private var volume = 0f
    private val redraw = Runnable { invalidate() }
    private val sparkle = Path().apply {
        moveTo(0f, -1f)
        quadTo(.14f, -.16f, .8f, 0f)
        quadTo(.14f, .16f, 0f, 1f)
        quadTo(-.14f, .16f, -.8f, 0f)
        quadTo(-.14f, -.16f, 0f, -1f)
    }

    var move: (Int, Int) -> Unit = { _, _ -> }
    enum class Badge { NONE, STOP, CLOSE }

    var badge = Badge.NONE
        set(value) {
            if (field == value) return
            field = value
            tracking = false
            isPressed = false
            invalidate()
        }
    var mood = PipMood.IDLE
        set(value) {
            if (field == value) return
            field = value
            since = SystemClock.uptimeMillis()
            volume = 0f
            sampled = 0L
            setImageResource(value.art)
            setImageLevel(0)
            invalidate()
        }
    var level = 0f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
            sampled = SystemClock.uptimeMillis()
        }

    init {
        filterTouchesWhenObscured = true
        background = null
        setPadding(0, 0, 0, 0)
        setImageResource(mood.art)
        scaleType = ScaleType.FIT_CENTER
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val r = minOf(w, h) * 0.49f
        if (r > 0f) shade = RadialGradient(w / 2f, h * 0.558f, r,
            intArrayOf(0x51221933, 0x46221933, 0x20221933, 0x00221933),
            floatArrayOf(0f, 0.67f, 0.84f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val animate = ValueAnimator.areAnimatorsEnabled() && isShown && windowVisibility == VISIBLE
        val now = SystemClock.uptimeMillis()
        val elapsed = if (animate) now - since else 0L
        val x = width / 2f
        val y = height / 2f
        val half = minOf(x, y)
        val moodTime = if (animate) (elapsed / 340f).coerceAtMost(1f) else 1f
        val bounce = sin(moodTime * PI).toFloat()
        var scale = if (isPressed) 0.92f else 1f
        var rotate = 0f
        var rise = 0f
        var shake = 0f
        val breath = if (animate) sin((elapsed % 3980L) * 2 * PI / 3980).toFloat() else 0f
        // Slow breathing needs fewer redraws than a tap or a moving mouth.
        var frame = 96L
        var alternate = false
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = density
        brush.color = mood.accent
        val saved = canvas.save()
        when (mood) {
            PipMood.IDLE -> {
                val drift = elapsed % 9100L
                alternate = drift in 1820L..1970L || drift in 6360L..6500L
                val peek = sin(PI * ((drift - 930) / 2040f).coerceIn(0f, 1f)).toFloat()
                rise = .75f + 1.08f * breath + .36f * peek
                rotate = 1.6f * breath - 5f * peek * peek
                scale *= .955f + .011f * breath
                if (peek > 0f) frame = 65L
            }
            PipMood.SPEAKING -> {
                val beat = sin((elapsed % 760L) * 2 * PI / 760).toFloat()
                alternate = when (elapsed % 1520L) {
                    in 0L..220L, in 338L..516L, in 745L..960L, in 1030L..1260L -> true
                    else -> false
                }
                scale *= 0.86f + 0.014f * beat
                rise = 0.84f * beat
                rotate = 2.4f * breath
                brush.strokeWidth = density * 1.8f
                val r = half * (0.9f + 0.035f * beat)
                canvas.drawArc(x - r, y - r, x + r, y + r, 158f, 44f, false, brush)
                canvas.drawArc(x - r, y - r, x + r, y + r, -22f, 44f, false, brush)
                frame = 40L
            }
            PipMood.LISTENING -> {
                val strength = if (animate) level * (1f - (now - sampled) / 360f).coerceIn(0f, 1f) else 0f
                volume += (strength - volume) * if (strength > volume) 0.48f else 0.22f
                scale *= 0.845f + 0.061f * volume
                rotate = 2.1f * breath + 2.4f * volume
                rise = 0.58f * breath + 0.9f * volume
                repeat(2) { i ->
                    val cycle = ((elapsed + i * 590L) % 1180L) / 1180f
                    val r = half * (0.74f + 0.22f * cycle + 0.045f * volume)
                    brush.alpha = ((0.46f + 0.5f * volume) * (1f - cycle) * 255).roundToInt()
                    brush.strokeWidth = (1.25f + 1.6f * volume) * density
                    canvas.drawCircle(x, y, r, brush)
                }
                frame = if (volume > .06f) 32L else 46L
            }
            PipMood.THINKING -> {
                val tilt = sin((elapsed % 2600L) * 2 * PI / 2600).toFloat()
                rotate = -3f + 4f * tilt
                scale *= 0.85f
                canvas.translate(half * 0.1f, half * (0.11f - 0.035f * tilt))
                frame = 48L
            }
            PipMood.WORKING -> {
                val cycle = (elapsed % 1360L) / 1360f
                val r = half * 0.93f
                brush.strokeWidth = 1.7f * density
                brush.alpha = 210
                canvas.drawArc(x - r, y - r, x + r, y + r, cycle * 360f, 78f, false, brush)
                brush.alpha = 146
                canvas.drawArc(x - r, y - r, x + r, y + r, cycle * 360f + 94f, 13f, false, brush)
                rotate = sin(cycle * 2 * PI).toFloat() * 2.1f
                scale *= 0.92f
                frame = 32L
            }
            PipMood.PAUSED -> {
                rise = .62f * breath
                brush.alpha = 210
                canvas.drawCircle(x, y, half * 0.93f, brush)
                scale *= 0.9f
            }
            PipMood.ERROR, PipMood.DONE -> {
                if (mood == PipMood.ERROR) shake = 2.5f * bounce * sin(moodTime * 6 * PI).toFloat()
                else rise = 2.8f * bounce
                rise += .86f * breath
                rotate = 1.5f * breath
                brush.alpha = (230 * (1f - moodTime)).roundToInt()
                brush.strokeWidth = density * 1.6f
                scale *= 0.92f + 0.065f * moodTime
                canvas.drawCircle(x, y, half * (0.91f + 0.05f * moodTime), brush)
            }
        }
        // Squash once when the mood changes, then settle with a small stretch.
        val squash = if (mood == PipMood.ERROR || mood == PipMood.DONE) 0f
            else 0.07f * sin(moodTime * 2 * PI).toFloat() * (1f - moodTime)
        if (moodTime < 1f) frame = 16L
        canvas.translate(shake * density, -rise * density)
        canvas.scale(scale, scale, x, y)
        canvas.scale(1f + squash, 1f - squash, x, height * 0.86f)
        canvas.rotate(rotate, x, y)
        brush.style = Paint.Style.FILL
        brush.alpha = 255
        brush.shader = shade
        canvas.drawCircle(x, height * 0.54f, half * 1.02f, brush)
        brush.shader = null
        val face = if (alternate) 1 else 0
        if (drawable.level != face) setImageLevel(face)
        super.onDraw(canvas)
        if (mood == PipMood.IDLE && badge == Badge.NONE) {
            val pulse = sin((elapsed % 5100L) * PI / 5100).toFloat()
            val radius = density * (3.25f + 1.6f * pulse * pulse)
            canvas.translate(x - .73f * half, y - .63f * half - breath * density)
            canvas.rotate(16f * breath)
            canvas.scale(radius, radius)
            brush.color = 0xFFFFB548.toInt()
            canvas.drawPath(sparkle, brush)
        }
        canvas.restoreToCount(saved)
        if (mood == PipMood.THINKING) drawThought(canvas, elapsed)
        if (badge != Badge.NONE) drawBadge(canvas)
        removeCallbacks(redraw)
        if (animate) {
            if (frame <= 16L) postInvalidateOnAnimation() else postOnAnimationDelayed(redraw, frame - 8L)
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate() else removeCallbacks(redraw)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(redraw)
        removeCallbacks(hold)
        tracking = false
        isPressed = false
        super.onDetachedFromWindow()
    }

    private fun drawThought(canvas: Canvas, elapsed: Long) {
        val u = minOf(width, height) / 48f
        fun bubble(color: Int, inset: Float) {
            brush.color = color
            val edge = (0.5f + inset) * u
            val radius = (7f - inset) * u
            canvas.drawRoundRect(edge, edge, 24f * u - edge, 15f * u - edge, radius, radius, brush)
            canvas.drawCircle(5f * u, 18f * u, (2.8f - inset) * u, brush)
            canvas.drawCircle(8.5f * u, 22.5f * u, (1.9f - 0.85f * inset) * u, brush)
        }
        bubble(Color.WHITE, 0f)
        bubble(PipMood.THINKING.accent, 1f)
        brush.color = Color.WHITE
        repeat(3) { i ->
            val t = ((elapsed % 1300L - i * 190) / 490f).coerceIn(0f, 1f)
            val wave = sin(PI * t).toFloat()
            val lift = wave * wave
            canvas.drawCircle((7f + i * 5f) * u, (7.8f - 1.8f * lift) * u, (1.55f + 0.4f * lift) * u, brush)
        }
    }

    private fun drawBadge(canvas: Canvas) {
        val x = width - 9.9f * density
        val y = height - 9.9f * density
        brush.color = Color.WHITE
        canvas.drawCircle(x, y, 9.8f * density, brush)
        brush.color = if (badge == Badge.STOP) 0xFFE22D46.toInt() else 0xFF3E3C56.toInt()
        canvas.drawCircle(x, y, 8.4f * density, brush)
        val half = 3.65f * density
        brush.color = Color.WHITE
        if (badge == Badge.STOP) {
            canvas.drawRoundRect(x - half, y - half, x + half, y + half, density, density, brush)
        } else {
            brush.strokeWidth = 1.85f * density
            canvas.drawLine(x - half, y - half, x + half, y + half, brush)
            canvas.drawLine(x - half, y + half, x + half, y - half, brush)
        }
    }

    override fun performClick() = super.performClick()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (badge == Badge.STOP) {
                    tracking = false
                    performClick()
                    return true
                }
                downX = event.rawX
                downY = event.rawY
                dragging = false
                tracking = true
                isPressed = true
                if (isLongClickable) postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (tracking) {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (abs(dx) > slop || abs(dy) > slop) dragging = true
                if (dragging) {
                    removeCallbacks(hold)
                    move(dx.roundToInt(), dy.roundToInt())
                    downX = event.rawX
                    downY = event.rawY
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    removeCallbacks(hold)
                    isPressed = false
                    tracking = false
                    if (!dragging) performClick()
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                tracking = false
                isPressed = false
            }
        }
        invalidate()
        return true
    }
}
