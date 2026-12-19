package dev.freedive

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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
    LISTENING(R.drawable.pip_listening, 0xFFFF7146.toInt()),
    THINKING(R.drawable.pip_thinking, 0xFFA287FF.toInt()),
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
    private var since = SystemClock.uptimeMillis()
    private var sampled = 0L
    private var volume = 0f
    private val redraw = Runnable { invalidate() }
    private var eyesClosed = false

    var move: (Int, Int) -> Unit = { _, _ -> }
    var stopping = false
        set(value) {
            field = value
            invalidate()
        }
    var locked = false
        set(value) {
            field = value
            invalidate()
        }
    var mood = PipMood.IDLE
        set(value) {
            if (field == value) return
            field = value
            since = SystemClock.uptimeMillis()
            setImageResource(value.art)
            invalidate()
        }
    var level = 0f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
            sampled = SystemClock.uptimeMillis()
            if (mood == PipMood.LISTENING) invalidate()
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
        val animate = ValueAnimator.areAnimatorsEnabled()
        val now = SystemClock.uptimeMillis()
        val elapsed = if (animate) now - since else 0L
        val x = width / 2f
        val y = height / 2f
        val half = minOf(x, y)
        val moodTime = (elapsed / 390f).coerceAtMost(1f)
        val bounce = sin(moodTime * PI).toFloat()
        var scale = if (isPressed) 0.92f else 1f
        var rotate = 0f
        var rise = 0f
        var shake = 0f
        var frame = 0L
        var blinking = false
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = density
        brush.color = mood.accent
        when (mood) {
            PipMood.IDLE -> {
                val drift = elapsed % 6600L
                if (drift < 1760L) {
                    blinking = drift in 820L..960L
                    rise = 0.5f * (1f - kotlin.math.cos(2 * PI * drift / 1760).toFloat())
                    rotate = -2.8f * rise
                    frame = 42L
                } else frame = 6600L - drift
            }
            PipMood.LISTENING -> {
                val strength = level * (1f - (now - sampled) / 360f).coerceIn(0f, 1f)
                volume += (strength - volume) * if (strength > volume) 0.48f else 0.22f
                scale *= 0.82f + 0.065f * volume
                repeat(2) { i ->
                    val cycle = ((elapsed + i * 590L) % 1180L) / 1180f
                    val r = half * (0.74f + 0.22f * cycle + 0.045f * volume)
                    brush.alpha = ((0.46f + 0.5f * volume) * (1f - cycle) * 255).roundToInt()
                    brush.strokeWidth = (1.25f + 1.6f * volume) * density
                    canvas.drawCircle(x, y, r, brush)
                }
                frame = 28L
            }
            PipMood.THINKING, PipMood.WORKING -> {
                val thinking = mood == PipMood.THINKING
                val period = if (thinking) 2_600L else 1_360L
                val cycle = (elapsed % period).toFloat() / period
                val r = half * 0.93f
                brush.strokeWidth = 1.7f * density
                brush.alpha = 210
                canvas.drawArc(x - r, y - r, x + r, y + r, cycle * 360f, 78f, false, brush)
                brush.alpha = 146
                canvas.drawArc(x - r, y - r, x + r, y + r, cycle * 360f + 94f, 13f, false, brush)
                rotate = sin(cycle * 2 * PI).toFloat() * if (thinking) 3.8f else 2.1f
                scale *= 0.92f
                frame = 32L
            }
            PipMood.PAUSED -> {
                brush.alpha = 210
                canvas.drawCircle(x, y, half * 0.93f, brush)
                scale *= 0.9f
            }
            PipMood.ERROR, PipMood.DONE -> {
                if (mood == PipMood.ERROR) shake = 2.5f * bounce * sin(moodTime * 6 * PI).toFloat()
                else rise = 2.8f * bounce
                brush.alpha = (230 * (1f - moodTime)).roundToInt()
                brush.strokeWidth = density * 1.6f
                scale *= 0.92f + 0.08f * moodTime
                canvas.drawCircle(x, y, half * (0.91f + 0.05f * moodTime), brush)
            }
        }
        // Squash once when the mood changes, then settle with a small stretch.
        val squash = if (mood == PipMood.ERROR || mood == PipMood.DONE) 0f
            else 0.07f * sin(moodTime * 2 * PI).toFloat() * (1f - moodTime)
        if (moodTime < 1f) frame = 16L
        val saved = canvas.save()
        canvas.translate(shake * density, -rise * density)
        canvas.scale(scale, scale, x, y)
        canvas.scale(1f + squash, 1f - squash, x, height * 0.86f)
        canvas.rotate(rotate, x, y)
        brush.style = Paint.Style.FILL
        brush.alpha = 255
        brush.shader = shade
        canvas.drawCircle(x, height * 0.54f, half * 1.02f, brush)
        brush.shader = null
        if (blinking != eyesClosed) {
            eyesClosed = blinking
            setImageLevel(if (blinking) 1 else 0)
        }
        super.onDraw(canvas)
        canvas.restoreToCount(saved)
        if (stopping) stopBadge(canvas)
        else if (locked) lockBadge(canvas)
        removeCallbacks(redraw)
        if (animate && frame > 0 && isShown) postDelayed(redraw, frame)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(redraw)
        tracking = false
        isPressed = false
        super.onDetachedFromWindow()
    }

    private fun stopBadge(canvas: Canvas) {
        val x = width - 9.9f * density
        val y = height - 9.9f * density
        brush.color = Color.WHITE
        canvas.drawCircle(x, y, 9.8f * density, brush)
        brush.color = 0xFFE22D46.toInt()
        canvas.drawCircle(x, y, 8.4f * density, brush)
        val half = 3.65f * density
        brush.color = Color.WHITE
        canvas.drawRoundRect(x - half, y - half, x + half, y + half, density, density, brush)
    }

    private fun lockBadge(canvas: Canvas) {
        val x = width - 9.9f * density
        val y = height - 9.9f * density
        brush.style = Paint.Style.FILL
        brush.color = Color.WHITE
        canvas.drawCircle(x, y, 9.8f * density, brush)
        brush.color = 0xFF6350CC.toInt()
        canvas.drawCircle(x, y, 8.4f * density, brush)
        brush.color = Color.WHITE
        canvas.drawRoundRect(x - 3.6f * density, y - 1f * density, x + 3.6f * density, y + 4.2f * density,
            density, density, brush)
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = 1.5f * density
        canvas.drawArc(x - 2.3f * density, y - 4.6f * density, x + 2.3f * density, y + 0.6f * density,
            180f, 180f, false, brush)
        brush.style = Paint.Style.FILL
    }

    override fun performClick() = super.performClick()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (stopping) {
                    tracking = false
                    performClick()
                    return true
                }
                downX = event.rawX
                downY = event.rawY
                dragging = false
                tracking = true
                isPressed = true
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (tracking) {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (abs(dx) > slop || abs(dy) > slop) dragging = true
                if (dragging) {
                    move(dx.roundToInt(), dy.roundToInt())
                    downX = event.rawX
                    downY = event.rawY
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    isPressed = false
                    tracking = false
                    if (!dragging) performClick()
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                tracking = false
                isPressed = false
            }
        }
        invalidate()
        return true
    }
}
