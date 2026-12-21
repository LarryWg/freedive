package dev.freedive

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.isVisible
import java.util.concurrent.Executors

internal enum class SetupStep { WELCOME, MODEL, ACCESS, TRY }

internal val SetupStep.next get() = SetupStep.entries.getOrNull(ordinal + 1)
internal val SetupStep.previous get() = SetupStep.entries.getOrNull(ordinal - 1)

internal data class SetupProgress(val model: Boolean, val access: Boolean) {
    val missing get() = when {
        !model -> SetupStep.MODEL
        !access -> SetupStep.ACCESS
        else -> null
    }

    // Reopening the guide skips to the first unfinished step.
    fun start(seen: Boolean) = if (seen) missing ?: SetupStep.TRY else SetupStep.WELCOME

    fun done(step: SetupStep) = when (step) {
        SetupStep.MODEL -> model
        SetupStep.ACCESS -> access
        else -> true
    }
}

internal fun opensSetup(seen: Boolean, launcher: Boolean, restored: Boolean) = !seen && launcher && !restored

internal var Context.setupSeen: Boolean
    get() = getSharedPreferences("control_options", Context.MODE_PRIVATE).getBoolean("setup_seen", false)
    set(value) = getSharedPreferences("control_options", Context.MODE_PRIVATE).edit {
        putBoolean("setup_seen", value)
    }

class SetupGuide : Activity() {
    private val ui by lazy { ControlViews(this) }
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var step: SetupStep
    private var shown: List<Any?>? = null
    private var phoneReady = false
    private var phoneCard: View? = null
    private val progress get() = SetupProgress(ModelSession.current != null, ControlService.connected != null)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        preparePipWindow()
        step = state?.getInt(STEP)?.let(SetupStep.entries::getOrNull) ?: progress.start(setupSeen)
        worker.execute {
            val ready = phoneModelSetup() == PhoneSetup.READY
            runOnUiThread {
                phoneReady = ready
                phoneCard?.isVisible = ready
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (shown != state()) render()
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putInt(STEP, step.ordinal)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        step.previous?.let(::go) ?: close()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun state() = listOf(step, ModelSession.current, ControlService.connected != null,
        agentScreenAccess, agentVision)

    private fun go(target: SetupStep) {
        step = target
        render(animate = true)
    }

    private fun close() {
        setupSeen = true
        finish()
    }

    private fun render(animate: Boolean = false) = with(ui) {
        shown = state()
        phoneCard = null
        val progress = progress
        val margin = pageMargin()
        // Skip, Back and Next stay on screen at large font sizes. Only the step scrolls.
        val content = column().apply {
            setBackgroundColor(ink)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or
                    WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            }
            addView(top().apply { setPadding(margin, dp(14), margin, 0) }, MATCH_PARENT, WRAP_CONTENT)
            addView(page {
                when (step) {
                    SetupStep.WELCOME -> welcome(this)
                    SetupStep.MODEL -> model(this)
                    SetupStep.ACCESS -> access(this, progress.access)
                    SetupStep.TRY -> tryIt(this, progress.missing)
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(controls(progress).apply { setPadding(margin, dp(8), margin, dp(16)) }, MATCH_PARENT, WRAP_CONTENT)
        }
        content.accessibilityPaneTitle = getString(TITLES.getValue(step))
        setContentView(content)
        if (animate && ValueAnimator.areAnimatorsEnabled()) {
            content.alpha = 0f
            content.animate().alpha(1f).duration = 180
        }
    }

    private fun ControlViews.top() = LinearLayout(this@SetupGuide).apply {
        gravity = Gravity.CENTER_VERTICAL
        val dots = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            isScreenReaderFocusable = true
            contentDescription = getString(R.string.setup_progress, step.ordinal + 1, SetupStep.entries.size)
            for (each in SetupStep.entries) {
                addView(View(context).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    background = shape(if (each <= step) mint else (muted and 0x66FFFFFF), 4)
                }, LinearLayout.LayoutParams(dp(if (each == step) 20 else 8), dp(8)).apply { marginEnd = dp(6) })
            }
        }
        addView(dots, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (step != SetupStep.TRY) addView(button(R.string.setup_skip, R.id.setup_skip, ink).apply {
            setTextColor(muted)
            setOnClickListener { close() }
        })
    }

    private fun ControlViews.heading(name: Int, detail: Int, body: LinearLayout) = with(body) {
        line(title(name, if (compact) 22 else 26), 12)
        line(label(detail, 16), 8)
    }

    private fun ControlViews.welcome(body: LinearLayout) = with(body) {
        if (config.screenHeightDp >= 560 && config.fontScale <= 1.3f) {
            addView(PipPortrait(context).apply {
                background = shape(ink, 28)
                clipToOutline = true
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(if (config.screenHeightDp < 720) 160 else 220)).apply {
                topMargin = dp(8)
            })
        }
        line(title(R.string.pip_greeting, if (compact) 28 else 32).apply { id = R.id.setup_welcome }, 20)
        line(label(R.string.setup_welcome, 18, primaryText), 8)
        line(label(R.string.setup_safety, 16, primaryText).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            compoundDrawablePadding = dp(12)
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon(R.drawable.pip_stop, rose), null, null, null)
            background = shape(surface, 18)
        }, 20)
    }

    private fun ControlViews.model(body: LinearLayout) = with(body) {
        heading(R.string.control_model_setup, R.string.setup_model_detail, this)
        ModelSession.current?.let { session ->
            line(label(size = 16, color = mint).apply {
                id = R.id.setup_model
                typeface = strong
                text = getString(R.string.setup_using, session.description(context))
            }, 14)
        }
        fun card(name: Int, detail: Int, icon: Int, arrow: Int, provider: ModelProvider? = null, group: Int = 0) =
            option(name, detail, icon, arrow).apply {
                setOnClickListener {
                    val choice = Intent(context, ModelSettings::class.java)
                    if (provider != null) choice.putExtra(ModelSettings.PROVIDER, provider.name)
                    startActivity(choice.putExtra(ModelSettings.GROUP, group))
                }
            }
        line(card(R.string.sign_in_chatgpt, R.string.sign_in_plan, R.drawable.model_chat, R.drawable.model_external,
            ModelProvider.CHATGPT), 16)
        line(card(R.string.sign_in_openrouter, R.string.sign_in_credits, R.drawable.model_route,
            R.drawable.model_external, ModelProvider.OPENROUTER))
        line(card(R.string.model_key_choice, R.string.model_key_options, R.drawable.model_key, R.drawable.model_next,
            group = R.id.model_keys))
        line(card(R.string.model_server, R.string.model_server_hint, R.drawable.model_server, R.drawable.model_next,
            group = R.id.model_servers))
        val phone = card(R.string.provider_phone, R.string.model_on_phone, R.drawable.model_device,
            R.drawable.model_next, ModelProvider.PHONE).apply { isVisible = phoneReady }
        phoneCard = phone
        line(phone)
        line(button(R.string.setup_local, R.id.setup_local).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.model_external, 0)
            setOnClickListener { link(LOCAL_MODELS) }
        }, 12)
    }

    private fun ControlViews.access(body: LinearLayout, enabled: Boolean) = with(body) {
        line(title(R.string.setup_access_title, if (compact) 22 else 26), 12)
        line(label(R.string.control_disclosure, 16, primaryText), 8)
        line(label(R.string.setup_access_sent, 16), 10)
        line(label(R.string.setup_access_off, 16), 10)
        if (enabled) {
            line(label(R.string.setup_access_on, 17, mint).apply {
                id = R.id.setup_access_state
                typeface = strong
            }, 20)
            return@with
        }
        val open = button(R.string.control_open_settings, R.id.control_access, primaryText).apply {
            isEnabled = false
            alpha = 0.5f
            setOnClickListener { openAccessibility() }
        }
        line(check(R.string.setup_understand, R.id.setup_understand).apply {
            setTextColor(primaryText)
            setOnCheckedChangeListener { _, checked ->
                open.isEnabled = checked
                open.alpha = if (checked) 1f else 0.5f
            }
        }, 16)
        line(open, 6)
        line(label(R.string.setup_restricted, 14), 18)
        line(button(R.string.setup_restricted_link).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.model_external, 0)
            setOnClickListener { link(RESTRICTED_SETTINGS) }
        })
    }

    private fun ControlViews.tryIt(body: LinearLayout, missing: SetupStep?) = with(body) {
        heading(R.string.setup_try_title, R.string.setup_try_detail, this)
        val status = label(size = 15, color = rose).apply {
            id = R.id.setup_status
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        if (missing != null) {
            status.setText(if (missing == SetupStep.MODEL) R.string.setup_try_model else R.string.setup_try_access)
            line(status, 12)
            line(button(TITLES.getValue(missing), R.id.setup_finish, primaryText).apply {
                setOnClickListener { go(missing) }
            })
        }
        for (request in listOf(R.string.setup_try_timer, R.string.setup_try_leaves)) {
            line(button(request, color = Color.WHITE).apply {
                setTextColor(primaryText)
                typeface = font
                textSize = 16f
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(12), dp(12))
                compoundDrawablePadding = dp(12)
                setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, icon(R.drawable.pip_send, mint), null)
                isEnabled = missing == null
                alpha = if (isEnabled) 1f else 0.5f
                setOnClickListener { start(getString(request), status) }
            }, 10)
        }
        if (missing == null) line(status, 10)
        if (ModelSession.current != null) {
            line(option(R.string.pip_agent, R.string.setup_agent_off, R.drawable.pip_model,
                R.drawable.model_next, R.id.setup_agent).apply {
                text = itemText(R.string.pip_agent, getString(when {
                    agentVision -> R.string.pip_vision_mode
                    agentScreenAccess -> R.string.setup_agent_on
                    else -> R.string.setup_agent_off
                }))
                setOnClickListener { startActivity(Intent(context, PipSettings::class.java)) }
            }, 18)
        }
        line(label(R.string.setup_try_later, 15), 14)
    }

    private fun ControlViews.controls(progress: SetupProgress) = column().apply {
        val next = button(when {
            step == SetupStep.TRY -> R.string.setup_done
            progress.done(step) -> R.string.setup_next
            else -> R.string.setup_later
        }, R.id.setup_next, primaryText).apply {
            setOnClickListener { step.next?.let(::go) ?: close() }
        }
        val back = step.previous?.let { previous ->
            button(R.string.pip_back, R.id.setup_back).apply { setOnClickListener { go(previous) } }
        }
        if (back == null) line(next, 0) else row(back, next, gap = 0, stack = compact)
    }

    private fun start(request: String, status: TextView) {
        if (!hasWindowFocus()) return
        val service = ControlService.connected ?: return render()
        if (service.startGoal(request)) {
            setupSeen = true
            moveTaskToBack(true)
            finish()
        } else status.setText(R.string.control_unavailable)
    }

    private fun link(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, url, Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        private const val STEP = "step"
        private const val LOCAL_MODELS =
            "https://github.com/LarryWg/freedive/blob/main/docs/device-testing.md#test-with-your-own-model"
        private const val RESTRICTED_SETTINGS = "https://support.google.com/android/answer/12623953"
        private val TITLES = mapOf(
            SetupStep.WELCOME to R.string.pip_greeting,
            SetupStep.MODEL to R.string.control_model_setup,
            SetupStep.ACCESS to R.string.setup_access_title,
            SetupStep.TRY to R.string.setup_try_title
        )
    }
}
