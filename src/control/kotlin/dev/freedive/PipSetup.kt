package dev.freedive

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.content.edit

internal enum class PipWorkspace { SCREEN, BACKGROUND }
internal val Context.pipOptions get() = getSharedPreferences("control_options", Context.MODE_PRIVATE)
internal var Context.pipWorkspace: PipWorkspace
    get() = if (pipOptions.getBoolean("background", false)) PipWorkspace.BACKGROUND else PipWorkspace.SCREEN
    set(value) = pipOptions.edit { putBoolean("background", value == PipWorkspace.BACKGROUND) }

internal val Context.pipDark get() = when (pipOptions.getInt("appearance", 0)) {
    1 -> false
    2 -> true
    else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
}

internal fun Activity.applyPipTheme() = setTheme(if (pipDark) R.style.PipNightTheme else R.style.PipTheme)

internal fun Activity.showPipSetup(): Boolean {
    if (pipOptions.getBoolean("introduced", false) || ModelSession.current != null) return false
    startActivity(Intent(this, PipSetup::class.java))
    finish()
    return true
}

class PipSetup : PipSettingsPage() {
    private val ui by lazy { ControlViews(this) }
    private var page = 0
    private val titles = intArrayOf(R.string.intro_hello, R.string.intro_choose, R.string.intro_control,
        R.string.intro_privacy, R.string.intro_ready)
    private val descriptions = intArrayOf(R.string.intro_friend, R.string.intro_choose_detail,
        R.string.intro_control_detail, R.string.intro_privacy_detail, R.string.intro_ready_detail)
    private val poses = intArrayOf(R.drawable.pip_idle, R.drawable.pip_thinking, R.drawable.pip_working,
        R.drawable.pip_listening, R.drawable.pip_done)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        page = state?.getInt("page")?.coerceIn(titles.indices) ?: 0
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("page", page)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun enter(chat: Boolean? = null) {
        if (chat != null) getSharedPreferences("freedive.chat", MODE_PRIVATE).edit { putBoolean("chatOnly", chat) }
        pipOptions.edit { putBoolean("introduced", true) }
        startActivity(Intent(this, ControlActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    private fun render(direction: Int = 0): Unit = with(ui) {
        val first = page == 0
        val last = page == titles.lastIndex
        val model = ModelSession.current
        val root = column().apply {
            setBackgroundColor(ink)
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        val margin = pageMargin(420)
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(margin, dp(8), margin, 0)
            if (first) {
                addView(title(R.string.intro_brand, 21).apply {
                    setTextColor(mint)
                    compoundDrawablePadding = dp(6)
                    setCompoundDrawablesRelativeWithIntrinsicBounds(icon(R.drawable.chat_star, mint), null, null, null)
                })
            } else {
                addView(iconButton(R.drawable.pip_back, R.string.pip_back, card).apply {
                    setOnClickListener {
                        page -= 1
                        render(-1)
                    }
                })
                if (!compact) addView(label(size = 14).apply {
                    setPadding(dp(12), 0, 0, 0)
                    text = getString(R.string.intro_page, page + 1, titles.size)
                })
            }
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            if (!last) addView(button(R.string.intro_skip, color = Color.TRANSPARENT).apply {
                setTextColor(muted)
                setOnClickListener { enter() }
            })
        }
        root.addView(header, MATCH_PARENT, WRAP_CONTENT)
        val content = column().apply { gravity = Gravity.CENTER }
        val hero = PipPortrait(context, scene = first || last, pose = poses[page])
        val height = if (page == 3 && model != null) 112
            else (config.screenHeightDp * if (first) .38 else .25).toInt().coerceIn(110, 320)
        content.addView(hero, MATCH_PARENT, dp(height))
        val body = column().apply { setPadding(margin, dp(10), margin, dp(12)) }
        body.line(title(titles[page], if (compact) 28 else 32).apply { gravity = Gravity.CENTER }, 4)
        body.line(label(descriptions[page], 16).apply { gravity = Gravity.CENTER }, 12)
        when (page) {
            1 -> body.line(option(R.string.pip_model, R.string.control_model_setup, R.drawable.pip_model,
                R.drawable.model_next, R.id.control_model).apply {
                if (model != null) text = itemText(R.string.pip_model, model.recipient(context))
                setOnClickListener { startActivity(Intent(context, ModelSettings::class.java)) }
            }, 24)
            2 -> body.line(option(R.string.pip_access, if (ControlService.connected == null)
                R.string.pip_setup_step else R.string.control_enabled, R.drawable.pip_access,
                R.drawable.model_external, R.id.control_access).apply { setOnClickListener { accessSettings() } }, 24)
            3 -> body.line(sharingChoices(this@PipSetup), 18)
        }
        content.addView(body, MATCH_PARENT, WRAP_CONTENT)
        root.addView(ScrollView(context).apply {
            isFillViewport = true
            addView(content, MATCH_PARENT, WRAP_CONTENT)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        val footer = column().apply { setPadding(margin, dp(10), margin, dp(18)) }
        val dots = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            contentDescription = getString(R.string.intro_page, page + 1, titles.size)
            titles.indices.forEach { i ->
                addView(View(context).apply { background = shape(if (i <= page) mint else stroke, 5) },
                    LinearLayout.LayoutParams(dp(if (i == page) 24 else 8), dp(7)).apply { setMargins(dp(3), 0, dp(3), 0) })
            }
        }
        footer.line(dots, 0)
        footer.line(button(when {
            first -> R.string.intro_start
            last -> R.string.intro_phone
            else -> R.string.intro_next
        }, color = mint).apply {
            minHeight = dp(56)
            textSize = 17f
            setOnClickListener {
                if (last) enter(false) else {
                    page++
                    render(1)
                }
            }
        }, 22)
        if (last) footer.line(button(R.string.intro_chat).apply { setOnClickListener { enter(true) } })
        root.addView(footer, MATCH_PARENT, WRAP_CONTENT)
        setContentView(root)
        if (direction != 0 && ValueAnimator.areAnimatorsEnabled()) {
            body.translationX = direction * dp(14).toFloat()
            body.alpha = .55f
            body.animate().translationX(0f).alpha(1f).setDuration(230)
        }
    }
}
