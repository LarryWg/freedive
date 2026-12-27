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
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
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

internal class PipPortrait @JvmOverloads constructor(
    context: Context, private val scene: Boolean = true, private val pose: Int = R.drawable.pip_idle,
    interactive: Boolean = true
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val hills = if (scene) ContextCompat.getDrawable(context, R.drawable.pip_hills)?.mutate() else null
    private val edges = Paint()
    private val paper = context.getColor(if (context.pipDark) R.color.pip_night else R.color.pip_paper)
    private val sky = PipSky(context.pipDark)
    private val idle = if (pose == R.drawable.pip_idle)
        ContextCompat.getDrawable(context, R.drawable.pip_portrait_idle) as AnimationDrawable else null
    private val still = art(idle ?: ContextCompat.getDrawable(context, pose))
    private val done = art(null).apply { alpha = 0f }
    private val faces = arrayOf(still, done)
    private val viewport = Rect()
    private var shownInWindow = false
    private val scroll = ViewTreeObserver.OnScrollChangedListener { updateMotion() }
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
    private val accents = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            if (pip.width == 0) return
            val unit = minOf(pip.width.toFloat(), width * .54f)
            canvas.translate(width * .5f, pip.top + pip.height * .5f)
            canvas.scale(unit, unit)
            sky.draw(canvas, !scene, lift, rise)
        }
    }
    private val lift get() = if (pip.height == 0) 0f else
        (-body.translationY / (pip.height * .1f)).coerceIn(0f, 1f)
    private val shadow = Paint().apply {
        shader = RadialGradient(0f, 0f, 1f, 0x38633E5D, Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }
    private val breath = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2100
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            val t = it.animatedValue as Float
            // The scene stays cached while the character and accents move independently.
            accents.rotation = 4f * t - 2f
            accents.scaleX = .96f + .08f * t
            accents.scaleY = .96f + .08f * t
            accents.translationY = -3f * density * t
            for (art in faces) {
                art.scaleX = 1f - 0.012f * t
                art.scaleY = 1f + 0.029f * t
                art.rotation = 2.6f * t - 1.3f
            }
        }
    }
    private val settle = Runnable {
        (done.drawable as? AnimatedImageDrawable)?.stop()
        if (breath.isStarted && ValueAnimator.areAnimatorsEnabled()) {
            idle?.start()
            still.animate().alpha(1f).setDuration(145)
            done.animate().alpha(0f).setDuration(145).withEndAction { done.setImageDrawable(null) }
        } else {
            still.alpha = 1f
            done.alpha = 0f
            done.setImageDrawable(null)
        }
    }
    private var entry: Animator? = null
    private var hop: Animator? = null
    private var entered = false
    private var heldPose: Int? = null
    private var waveNext = true
    private val hello = Runnable {
        if (waveNext && done.alpha == 0f && breath.isStarted && ValueAnimator.areAnimatorsEnabled()) wave()
    }
    private var rise = 1f
    private val maxSize = (300 * density).roundToInt()

    init {
        setWillNotDraw(false)
        clipChildren = false
        addView(accents, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(pip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        if (interactive) pip.setOnClickListener {
            val held = heldPose
            if (held != null) greet(held, hold = true)
            else if (waveNext && idle != null && ValueAnimator.areAnimatorsEnabled()) wave()
            else {
                waveNext = true
                greet(R.drawable.pip_done)
            }
        }
        else importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun wave() {
        val animation = ContextCompat.getDrawable(context, R.drawable.pip_hello) as? AnimatedImageDrawable
            ?: return greet(R.drawable.pip_done)
        waveNext = false
        pip.removeCallbacks(hello)
        pip.removeCallbacks(settle)
        entry?.end()
        hop?.end()
        idle?.stop()
        still.animate().cancel()
        done.animate().cancel()
        still.alpha = 0f
        done.alpha = 1f
        done.setImageDrawable(animation)
        animation.repeatCount = 0
        animation.start()
        pip.postDelayed(settle, 1450)
    }

    fun rest() {
        heldPose = null
        pip.removeCallbacks(settle)
        settle.run()
    }

    fun greet(expression: Int, hold: Boolean = false) {
        if (hold) heldPose = expression
        if (!isShown) return
        pip.removeCallbacks(hello)
        pip.removeCallbacks(settle)
        if (!hold) pip.postDelayed(settle, 1350)
        idle?.stop()
        still.animate().cancel()
        done.animate().cancel()
        (done.drawable as? AnimatedImageDrawable)?.stop()
        done.setImageResource(expression)
        if (!ValueAnimator.areAnimatorsEnabled()) {
            still.alpha = 0f
            done.alpha = 1f
            return
        }
        still.animate().alpha(0f).setDuration(140)
        done.animate().alpha(1f).setDuration(140)
        entry?.end()
        if (hop?.isRunning != true) hop = hop().apply { start() }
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
            key(0.62f, 0f, AccelerateInterpolator()), key(1f, 0f)),
        PropertyValuesHolder.ofKeyframe(View.ROTATION, key(0f, 0f), key(0.46f, -6f),
            key(0.73f, 2f), key(1f, 0f))
    ).apply {
        duration = 760
        interpolator = LinearInterpolator()
        addUpdateListener { invalidateScene() }
    }

    private fun invalidateScene() {
        accents.invalidate()
        invalidate()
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
                invalidateScene()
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
        accents.layout(0, 0, width, height)
        accents.pivotY = y + size / 2f
        for (view in arrayOf(body, still, done)) {
            view.pivotX = size / 2f
            view.pivotY = size * PAWS
        }
        if (shownInWindow) updateMotion()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h == 0 || hills == null) return
        val scale = maxOf(w.toFloat() / hills.intrinsicWidth, h.toFloat() / hills.intrinsicHeight)
        val imageWidth = (hills.intrinsicWidth * scale).toInt()
        val imageHeight = (hills.intrinsicHeight * scale).toInt()
        val x = (w - imageWidth) / 2
        val y = ((h - imageHeight) * HILL_TOP).toInt()
        hills.setBounds(x, y, x + imageWidth, y + imageHeight)
        edges.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(paper, paper and 0xFFFFFF, paper and 0xFFFFFF, paper),
            floatArrayOf(0f, 0.3f, 0.74f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (shownInWindow == isVisible) return
        shownInWindow = isVisible
        if (isVisible) viewTreeObserver.addOnScrollChangedListener(scroll)
        else viewTreeObserver.removeOnScrollChangedListener(scroll)
        if (!isVisible || isLaidOut) updateMotion()
    }

    // Scrolling clips Pip without changing Android's visibility flags.
    private fun updateMotion() {
        val visible = shownInWindow && getGlobalVisibleRect(viewport)
        if (visible && ValueAnimator.areAnimatorsEnabled()) {
            if (breath.isStarted) return
            if (idle != null) {
                still.setImageDrawable(idle)
                idle.start()
            }
            breath.start()
            if (!entered && !scene && idle != null && pip.isClickable) pip.postDelayed(hello, 7500)
            if (!entered) enter()
        } else if (breath.isStarted || still.drawable === idle || !visible && done.alpha != 0f) {
            entry?.end()
            hop?.end()
            breath.cancel()
            for (art in arrayOf(still, done, accents)) {
                art.scaleX = 1f
                art.scaleY = 1f
                art.rotation = 0f
                art.translationY = 0f
            }
            idle?.stop()
            still.setImageResource(pose)
            pip.removeCallbacks(hello)
            pip.removeCallbacks(settle)
            still.animate().cancel()
            still.alpha = 1f
            done.animate().cancel()
            (done.drawable as? AnimatedImageDrawable)?.stop()
            done.setImageDrawable(null)
            done.alpha = 0f
        }
        if (visible) {
            entered = true
            // The keyboard may have hidden Pip when dictation started.
            if (done.drawable == null) heldPose?.let { greet(it, hold = true) }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (hills != null) {
            hills.alpha = (255 * rise).roundToInt()
            canvas.withTranslation(0f, (1f - rise) * 16 * density) { hills.draw(this) }
            canvas.drawPaint(edges)
        }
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

// Draw in units of Pip’s height so the accents stay clear of the face.
private class PipSky(dark: Boolean) {
    private val glow = Paint().apply {
        val color = if (dark) 0xFF6F394D.toInt() else 0xFFFFD3C0.toInt()
        shader = RadialGradient(0f, 0f, .74f, color, color and 0xFFFFFF, Shader.TileMode.CLAMP)
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val star = Path().apply {
        moveTo(0f, -1f)
        quadTo(.13f, -.13f, .82f, 0f)
        quadTo(.13f, .13f, 0f, 1f)
        quadTo(-.13f, .13f, -.82f, 0f)
        quadTo(-.13f, -.13f, 0f, -1f)
    }
    private val heart = Path().apply {
        moveTo(0f, .88f)
        cubicTo(-1.95f, -.52f, -.53f, -1.32f, 0f, -.57f)
        cubicTo(.53f, -1.32f, 1.95f, -.52f, 0f, .88f)
    }

    fun draw(canvas: Canvas, halo: Boolean, lift: Float, rise: Float) {
        val opacity = (rise * 255).roundToInt()
        if (halo) {
            glow.alpha = opacity
            canvas.drawCircle(0f, 0f, .74f, glow)
        }
        fun accent(path: Path, x: Float, y: Float, size: Float, tint: Int, angle: Float) {
            ink.color = tint
            ink.alpha = opacity
            canvas.withTranslation(x, y - .06f * lift) {
                rotate(angle + lift * 12)
                scale(size * (1f + .3f * lift), size * (1f + .3f * lift))
                drawPath(path, ink)
            }
        }
        accent(star, -.66f, -.15f, .091f, 0xFFFFB34E.toInt(), -9f)
        accent(star, -.54f, -.32f, .043f, 0xFF60BFAE.toInt(), 13f)
        accent(heart, .5f, -.41f, .083f, 0xFFF6738E.toInt(), 14f)
        if (halo) {
            accent(star, .66f, .1f, .072f, 0xFF66BAAD.toInt(), 8f)
            accent(star, .75f, -.03f, .032f, 0xFFFFAE50.toInt(), -8f)
        }
    }
}
