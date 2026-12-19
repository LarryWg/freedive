package dev.freedive

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.os.SystemClock
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

// Normal keeps the original timing. Calm also holds still briefly before contact.
internal enum class CursorSpeed(private val scale: Float, val dwellMs: Long) {
    CALM(2f, 320L), NORMAL(1f, 0L), QUICK(0.6f, 0L);

    fun flightMs(distanceDp: Float) = ((90 + distanceDp * 0.12f).toLong().coerceAtMost(160) * scale).roundToLong()
}

internal class PipCursor(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val drop = PipDrop(resources)
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        color = 0xFF8869EB.toInt()
    }
    private val easing = PathInterpolator(0.28f, 0.08f, 0.24f, 1f)
    private var flight: ValueAnimator? = null
    private val tip = PointF()
    private val tail = Array(9) { PointF() }
    private var tilt = 0f
    private var pulse = 0f
    private var pointingSince: Long? = null
    private var pointAbove = false
    private val dismiss = Runnable { clear() }
    var speed = CursorSpeed.NORMAL

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO
    }

    fun fly(
        from: PointF,
        to: PointF,
        swipe: PointF? = null,
        indicate: Boolean = false,
        above: Boolean = false,
        arrived: () -> Unit
    ) {
        clear()
        pointAbove = above
        val dx = to.x - from.x
        val dy = to.y - from.y
        val distance = hypot(dx, dy)
        val bend = minOf(distance * 0.24f, 72 * dp) / distance.coerceAtLeast(1f)
        val midX = from.x + dx / 2f
        val midY = from.y + dy / 2f
        var bendX = dy * bend
        var bendY = -dx * bend
        var fitted = false
        // Dispatch at contact. The tap ripple can finish while the app responds.
        val pace = if (ValueAnimator.areAnimatorsEnabled()) speed else CursorSpeed.NORMAL
        val durationMs = pace.flightMs(distance / dp)
        val contactMs = durationMs + pace.dwellMs
        val linger = if (swipe == null) 460L else 420L
        fun position(time: Float, point: PointF) {
            val t = easing.getInterpolation((time / durationMs).coerceIn(0f, 1f))
            val arc = 2f * t * (1 - t)
            point.set(from.x + dx * t + bendX * arc, from.y + dy * t + bendY * arc)
            if (swipe != null && time > contactMs) {
                val slide = easing.getInterpolation(((time - contactMs) / linger).coerceIn(0f, 1f))
                point.offset(swipe.x * slide, swipe.y * slide)
            }
        }
        var reached = false
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = contactMs + linger
            interpolator = null
            addUpdateListener { animator ->
                if (flight !== animator) return@addUpdateListener
                // The overlay can receive a flight before its first layout.
                if (!fitted && width > 0 && height > 0) {
                    val maxX = width.toFloat()
                    val maxY = height.toFloat()
                    val inside = midX + bendX in 0f..maxX && midY + bendY in 0f..maxY
                    val direction = if (inside) 1f else -1f
                    bendX = (midX + bendX * direction).coerceIn(0f, maxX) - midX
                    bendY = (midY + bendY * direction).coerceIn(0f, maxY) - midY
                    fitted = true
                }
                val time = animator.animatedFraction * duration
                val contact = !reached && time >= contactMs
                val visibleTime = if (contact) contactMs.toFloat() else time
                position(visibleTime, tip)
                tail.forEachIndexed { i, point -> position(visibleTime - (tail.size - i) * 2.5f, point) }
                pulse = ((time - contactMs) / linger).coerceIn(0f, 1f)
                tilt = ((tip.x - tail.first().x) / dp * 0.12f).coerceIn(-10f, 10f)
                alpha = minOf(1f, time / 32f, (1f - pulse) * 3).coerceAtLeast(0f)
                invalidate()
                if (contact) {
                    reached = true
                    if (indicate) {
                        flight = null
                        animator.cancel()
                        pointingSince = SystemClock.uptimeMillis()
                        alpha = 1f
                        tilt = 0f
                        postDelayed(dismiss, 5_000L)
                    }
                    arrived()
                }
                if (animator.animatedFraction == 1f && flight === animator) {
                    flight = null
                    visibility = GONE
                }
            }
        }
        flight = animator
        visibility = VISIBLE
        animator.start()
    }

    fun clear() {
        removeCallbacks(dismiss)
        pointingSince = null
        val pending = flight
        flight = null
        pending?.cancel()
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        pointingSince?.let { start ->
            val ring = if (ValueAnimator.areAnimatorsEnabled()) {
                postInvalidateOnAnimation()
                (SystemClock.uptimeMillis() - start) % 1_250L / 1_250f
            } else 0.34f
            drop.draw(canvas, tip.x, tip.y, scale = 1.24f, pulse = ring, preferAbove = pointAbove)
            return
        }
        tail.forEachIndexed { i, p ->
            val next = tail.getOrNull(i + 1) ?: tip
            val t = (i + 1f) / tail.size
            trail.strokeWidth = (0.5f + 2f * t) * dp
            trail.alpha = (112f * t * t).roundToInt()
            canvas.drawLine(p.x, p.y, next.x, next.y, trail)
        }
        val press = sin((pulse * 2.5f).coerceIn(0f, 1f) * Math.PI).toFloat()
        drop.draw(canvas, tip.x, tip.y, 1f - 0.1f * press, tilt, pulse)
    }
}
