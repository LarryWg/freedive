package dev.freedive

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.text.inSpans
import androidx.core.text.scale
import kotlin.math.roundToInt

internal fun Activity.preparePipWindow() {
    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    if (Build.VERSION.SDK_INT < 35) {
        @Suppress("DEPRECATION")
        window.setDecorFitsSystemWindows(false)
    }
}

internal fun Context.readingTime(ms: Int) = getSystemService(AccessibilityManager::class.java)
    .getRecommendedTimeoutMillis(ms, AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)
    .toLong()

internal class ControlViews(val context: Context) {
    private val activity = context is Activity
    val ink = context.getColor(if (activity) R.color.pip_paper else R.color.pip_night)
    val mint = context.getColor(if (activity) R.color.pip_iris else R.color.pip_night_accent)
    val muted = context.getColor(if (activity) R.color.pip_subtle else R.color.pip_night_muted)
    val surface = context.getColor(if (activity) R.color.pip_mist else R.color.pip_night_surface)
    val rose = if (activity) Color.rgb(174, 50, 67) else context.getColor(R.color.pip_night_rose)
    val primaryText = context.getColor(if (activity) R.color.pip_night else R.color.pip_paper)
    val stroke = context.getColor(if (activity) R.color.pip_stroke else R.color.pip_night_stroke)
    val font by lazy { context.resources.getFont(R.font.pip_sans) }
    val strong by lazy { Typeface.create(font, 650, false) }
    val config = context.resources.configuration
    val compact = config.screenWidthDp < 350 || config.fontScale > 1.25f
    fun pageMargin(width: Int = 540) = maxOf(dp(if (compact) 16 else 22), dp((config.screenWidthDp - width) / 2))

    fun dp(size: Int) = (size * context.resources.displayMetrics.density).roundToInt()
    fun shape(color: Int, radius: Int = 15) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    fun ripple(color: Int, radius: Int = 16) = RippleDrawable(
        ColorStateList.valueOf(if (activity && Color.luminance(color) > 0.5f) 0x186350CC else 0x33FFFFFF),
        shape(color, radius), null
    )

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun LinearLayout.line(view: View, gap: Int = 8) {
        addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(gap) })
    }

    fun LinearLayout.row(vararg cells: View, gap: Int = 8, stack: Boolean = false) {
        val row = LinearLayout(context).apply {
            orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
        }
        cells.forEachIndexed { i, cell ->
            val params = if (stack) LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                if (i > 0) topMargin = dp(7)
            } else LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = dp(7)
            }
            row.addView(cell, params)
        }
        line(row, gap)
    }

    fun label(id: Int = 0, size: Int = 16, color: Int = muted) = TextView(context).apply {
        if (id != 0) setText(id)
        typeface = font
        textSize = size.toFloat()
        setTextColor(color)
        setLineSpacing(dp(2).toFloat(), 1f)
        isSaveEnabled = false
    }

    fun title(id: Int, size: Int = 22) = label(id, size, primaryText).apply {
        typeface = strong
        letterSpacing = if (size >= 24) -0.025f else -0.01f
        isAccessibilityHeading = true
    }

    fun button(title: Int, id: Int = View.NO_ID, color: Int = surface) = Button(context).apply {
        this.id = id
        setText(title)
        isAllCaps = false
        typeface = strong
        textSize = 15f
        minWidth = dp(48)
        minHeight = dp(48)
        setPadding(dp(8), dp(9), dp(8), dp(9))
        stateListAnimator = null
        elevation = 0f
        background = ripple(color, if (activity) 22 else 15)
        setTextColor(if (color == surface) mint else if (activity) Color.WHITE else ink)
        filterTouchesWhenObscured = true
        isSaveEnabled = false
    }

    fun icon(icon: Int, tint: Int = primaryText) =
        requireNotNull(ContextCompat.getDrawable(context, icon)).mutate().apply { setTint(tint) }

    fun iconButton(glyph: Int, description: Int, color: Int, tint: Int = primaryText) = ImageButton(context).apply {
        contentDescription = context.getString(description)
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setImageDrawable(icon(glyph, tint))
        background = ripple(color, 24)
        stateListAnimator = null
        filterTouchesWhenObscured = true
        isSaveEnabled = false
    }

    fun LinearLayout.header(name: Int, back: () -> Unit) {
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(iconButton(R.drawable.pip_back, R.string.pip_back, Color.WHITE).apply {
                setOnClickListener { back() }
            })
            addView(title(name, if (compact) 22 else 26), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginStart = dp(14)
            })
        }
        line(bar, 0)
    }

    fun LinearLayout.section(name: Int) {
        line(title(name, 15).apply { setTextColor(muted) }, 24)
    }

    fun itemText(name: Int, detail: CharSequence) = buildSpannedString {
        inSpans(TypefaceSpan(strong)) { append(context.getString(name)) }
        append('\n')
        color(muted) { scale(0.88f) { append(detail) } }
    }

    fun option(name: Int, detail: Int, icon: Int, arrow: Int, id: Int = View.NO_ID) =
        button(name, id, Color.WHITE).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(primaryText)
            typeface = font
            val inset = dp(if (compact) 12 else 16)
            setPadding(inset, dp(14), inset, dp(14))
            textSize = if (compact) 15f else 16f
            setLineSpacing(dp(3).toFloat(), 1f)
            text = itemText(name, context.getText(detail))
            compoundDrawablePadding = dp(if (compact) 10 else 14)
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, arrow, 0)
        }
    fun field(hint: Int, id: Int) = EditText(context).apply {
        this.id = id
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_ACTION_DONE
        setHint(hint)
        textSize = 16f
        typeface = font
        setTextColor(primaryText)
        setHintTextColor(muted)
        minHeight = dp(52)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        background = shape(if (activity) Color.WHITE else surface).apply { setStroke(dp(1), stroke) }
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
        isSaveEnabled = false
        filterTouchesWhenObscured = true
    }

    fun check(title: Int, id: Int) = CheckBox(context).apply {
        this.id = id
        setText(title)
        typeface = font
        buttonTintList = ColorStateList.valueOf(mint)
        setTextColor(muted)
        textSize = 15f
        minHeight = dp(48)
        isSaveEnabled = false
        filterTouchesWhenObscured = true
    }

    fun page(maxWidth: Int = 540, body: LinearLayout.() -> Unit) = ScrollView(context).apply {
        setBackgroundColor(ink)
        isFillViewport = true
        isFocusableInTouchMode = true
        setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or
                WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val margin = pageMargin(maxWidth)
        addView(column().apply {
            setPadding(margin, dp(14), margin, dp(24))
            body()
        }, MATCH_PARENT, WRAP_CONTENT)
    }
}
