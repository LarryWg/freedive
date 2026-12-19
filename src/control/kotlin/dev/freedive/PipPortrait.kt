package dev.freedive

import android.animation.Animator
import android.animation.Keyframe
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.ContextCompat
import androidx.core.graphics.withTranslation
import kotlin.math.roundToInt

internal class PipPortrait(context: Context) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val hills = requireNotNull(ContextCompat.getDrawable(context, R.drawable.pip_hills)).mutate()
    private val edges = Paint()
    private val sky = context.getColor(R.color.pip_blue)
    private val paper = context.getColor(R.color.pip_paper)
    private val idle = ContextCompat.getDrawable(context, R.drawable.pip_portrait_idle) as AnimationDrawable
    private val still = art(idle)
    private val done = art(ContextCompat.getDrawable(context, R.drawable.pip_done)).apply { alpha = 0f }
    private val body = FrameLayout(context).apply {
        addView(still)
        addView(done)
    }
    // Keep the touch target and accessibility bounds still while Pip moves.
    private val pip = object : FrameLayout(context) {
        override fun getAccessibilityClassName(): CharSequence = ImageView::class.java.name
    }.apply {
        clipChildren = false
        contentDescription = context.getString(R.string.pip_wave)
        addView(body)
    }
    private val shadow = Paint().apply {
        shader = RadialGradient(0f, 0f, 1f, 0x38633E5D, Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }
    private val breath = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2100
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            val t = it.animatedValue as Float
            for (art in arrayOf(still, done)) {
                art.scaleX = 1f - 0.008f * t
                art.scaleY = 1f + 0.022f * t
            }
        }
    }
    private val settle = Runnable {
        if (isShown && ValueAnimator.areAnimatorsEnabled()) {
            idle.start()
            done.animate().alpha(0f).setDuration(240)
        } else done.alpha = 0f
    }
    private var entry: Animator? = null
    private var hop: Animator? = null
    private var entered = false
    private var rise = 1f
    private val maxSize = (300 * density).roundToInt()

    init {
        setWillNotDraw(false)
        clipChildren = false
        addView(pip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        pip.setOnClickListener {
            pip.removeCallbacks(settle)
            pip.postDelayed(settle, 1300)
            idle.stop()
            if (!ValueAnimator.areAnimatorsEnabled()) {
                done.alpha = 1f
                return@setOnClickListener
            }
            done.animate().alpha(1f).setDuration(140)
            entry?.end()
            if (hop?.isRunning != true) hop = hop().apply { start() }
        }
    }

    private fun art(drawable: Drawable?) = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageDrawable(drawable)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun key(at: Float, value: Float, curve: TimeInterpolator = EASE) =
        Keyframe.ofFloat(at, value).apply { interpolator = curve }

    // Squash, hop with a stretch, land squash and settle, pivoting at the paws.
    private fun hop(): Animator = ObjectAnimator.ofPropertyValuesHolder(body,
        PropertyValuesHolder.ofKeyframe(View.SCALE_X, key(0f, 1f), key(0.16f, 1.1f), key(0.3f, 0.93f),
            key(0.46f, 1f), key(0.62f, 0.97f), key(0.72f, 1.12f), key(0.86f, 0.98f), key(1f, 1f)),
        PropertyValuesHolder.ofKeyframe(View.SCALE_Y, key(0f, 1f), key(0.16f, 0.88f), key(0.3f, 1.1f),
            key(0.46f, 1f), key(0.62f, 1.04f), key(0.72f, 0.87f), key(0.86f, 1.02f), key(1f, 1f)),
        PropertyValuesHolder.ofKeyframe(View.TRANSLATION_Y, key(0f, 0f), key(0.16f, 0f),
            key(0.46f, -0.1f * pip.height, DecelerateInterpolator()),
            key(0.62f, 0f, AccelerateInterpolator()), key(1f, 0f))
    ).apply {
        duration = 760
        interpolator = LinearInterpolator()
        addUpdateListener { invalidate() }
    }

    private fun enter() {
        val pop = OvershootInterpolator(1.8f)
        val soft = DecelerateInterpolator(2f)
        entry = ValueAnimator.ofFloat(0f, 1f).apply {
            // Wait for the window transition before the hills rise.
            duration = 740
            interpolator = LinearInterpolator()
            addUpdateListener {
                val t = ((it.animatedFraction * 740 - 120) / 620).coerceIn(0f, 1f)
                val p = ((t - 0.2f) / 0.8f).coerceIn(0f, 1f)
                val scale = 0.6f + 0.4f * pop.getInterpolation(p)
                rise = soft.getInterpolation((t / 0.7f).coerceAtMost(1f))
                body.alpha = (p * 3f).coerceAtMost(1f)
                body.scaleX = scale
                body.scaleY = scale
                body.translationY = (soft.getInterpolation(p) - 1f) * 0.08f * pip.height
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val size = minOf(maxSize, measuredWidth, (measuredHeight * 0.66f).toInt())
        val exact = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
        pip.measure(exact, exact)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val size = pip.measuredWidth
        val x = (width - size) / 2
        val y = (height * HILL_TOP - size * 0.87f).toInt()
        pip.layout(x, y, x + size, y + size)
        for (view in arrayOf(body, still, done)) {
            view.pivotX = size / 2f
            view.pivotY = size * PAWS
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h == 0) return
        val scale = maxOf(w.toFloat() / hills.intrinsicWidth, h.toFloat() / hills.intrinsicHeight)
        val imageWidth = (hills.intrinsicWidth * scale).toInt()
        val imageHeight = (hills.intrinsicHeight * scale).toInt()
        val x = (w - imageWidth) / 2
        val y = ((h - imageHeight) * HILL_TOP).toInt()
        hills.setBounds(x, y, x + imageWidth, y + imageHeight)
        edges.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(sky, sky and 0xFFFFFF, paper and 0xFFFFFF, paper),
            floatArrayOf(0f, 0.19f, 0.74f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && ValueAnimator.areAnimatorsEnabled()) {
            still.setImageDrawable(idle)
            if (done.alpha == 0f) idle.start()
            if (!breath.isStarted) breath.start()
            if (!entered) enter()
        } else {
            entry?.end()
            hop?.end()
            breath.cancel()
            for (art in arrayOf(still, done)) {
                art.scaleX = 1f
                art.scaleY = 1f
            }
            idle.stop()
            still.setImageResource(R.drawable.pip_idle)
            pip.removeCallbacks(settle)
            done.animate().cancel()
            done.alpha = 0f
        }
        if (isVisible) entered = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        hills.alpha = (255 * rise).roundToInt()
        canvas.withTranslation(0f, (1f - rise) * 16 * density) { hills.draw(this) }
        canvas.drawPaint(edges)
        val lift = if (pip.height > 0) (-body.translationY / (pip.height * 0.1f)).coerceIn(0f, 1f) else 0f
        shadow.alpha = (255 * body.alpha * (1f - 0.5f * lift)).roundToInt()
        canvas.withTranslation(width / 2f, pip.bottom - pip.height * 0.085f) {
            scale(pip.width * 0.44f * body.scaleX * (1f - 0.35f * lift), pip.height * 0.065f * (1f - 0.2f * lift))
            drawCircle(0f, 0f, 1f, shadow)
        }
    }

    private companion object {
        // Align the paws with the top of the foreground hill at any crop.
        const val HILL_TOP = 0.746f
        const val PAWS = 0.91f
        val EASE = AccelerateDecelerateInterpolator()
    }
}
