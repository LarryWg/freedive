package dev.freedive

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import java.util.concurrent.Executors

class ControlActivity : Activity() {
    private lateinit var toggle: Button
    private lateinit var setup: Button
    private lateinit var summary: Button
    private lateinit var goal: EditText
    private lateinit var status: TextView
    private lateinit var ask: ImageButton
    private lateinit var review: Button
    private lateinit var stop: ImageButton
    private lateinit var child: ChildSetup
    private lateinit var pages: List<View>
    private val tabs = mutableListOf<Button>()
    private var tab = 0
    private val ui by lazy { ControlViews(this) }
    private val worker = Executors.newSingleThreadExecutor()
    private var pending: (() -> Unit)? = null
    private var pendingLaunch: (() -> Unit)? = null
    private var listenWhenFocused = false
    private val narrowLandscape get() = resources.configuration.run {
        screenWidthDp > screenHeightDp && screenWidthDp < 760
    }
    private val launch = Runnable {
        val action = pendingLaunch
        cancel(null)
        action?.invoke()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        preparePipWindow()
        with(ui) {
            toggle = button(R.string.pip_setup, R.id.control_toggle, primaryText).apply {
                minHeight = dp(56)
                textSize = 17f
                background = ripple(primaryText, 28)
                setOnClickListener { togglePip() }
            }
            summary = button(R.string.pip_setup_hint, R.id.control_model_status).apply {
                typeface = font
                textSize = 14f
                setTextColor(muted)
                background = ripple(ink, 22)
                setOnClickListener { settings() }
            }
            review = button(R.string.confirm, R.id.model_review, mint).apply {
                visibility = View.GONE
                setOnClickListener { launch.run() }
            }
            status = label(size = 15, color = primaryText).apply {
                id = R.id.model_status
                gravity = Gravity.CENTER
                visibility = View.GONE
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                doAfterTextChanged { isVisible = !it.isNullOrEmpty() }
            }
            child = ChildSetup(this@ControlActivity, this)
            pages = listOf(homePage(header(true), composer()), page {
                line(header(false), 0)
                line(child.view, 20)
            })
            setContentView(FrameLayout(context).apply { pages.forEach(::addView) })
        }
        select(state?.getInt(TAB) ?: 0)
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putInt(TAB, tab)
    }

    private fun ControlViews.header(main: Boolean) = column().apply {
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(title(R.string.control_name, 24), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(iconButton(R.drawable.pip_settings, R.string.pip_settings, 0xBDFFFFFF.toInt()).apply {
                if (main) id = R.id.pip_settings
                setOnClickListener { settings() }
            })
        })
        line(tabBar(), 6)
    }

    // Each page has its own copy of the tabs. Selecting one keeps both in step.
    private fun ControlViews.tabBar() = LinearLayout(context).apply {
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.TabWidget"
                info.collectionInfo = AccessibilityNodeInfo.CollectionInfo(1, 2, false,
                    AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE)
            }
        }
        background = LayerDrawable(arrayOf(shape(stroke, 0))).apply {
            setLayerGravity(0, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL)
            setLayerHeight(0, dp(1))
        }
        listOf(R.string.control_tab_pip to R.id.control_tab_pip, R.string.control_tab_child to R.id.control_tab_child)
            .forEachIndexed { index, (name, viewId) ->
                val line = GradientDrawable().apply {
                    setColor(mint)
                    cornerRadii = FloatArray(8) { if (it < 4) dp(3).toFloat() else 0f }
                }
                val press = RippleDrawable(ColorStateList.valueOf(0x226350CC), null, shape(Color.WHITE, 12))
                val tab = button(name, viewId).apply {
                    textSize = 16f
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(12), dp(10), dp(12), dp(12))
                    background = LayerDrawable(arrayOf(press, line)).apply {
                        setLayerGravity(1, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL)
                        setLayerHeight(1, dp(3))
                        setLayerInsetRelative(1, dp(16), 0, dp(16), 0)
                    }
                    accessibilityDelegate = object : View.AccessibilityDelegate() {
                        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                            super.onInitializeAccessibilityNodeInfo(host, info)
                            info.className = "android.app.ActionBar\$Tab"
                            info.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo(0, 1, index, 1, false,
                                host.isSelected)
                        }
                    }
                    setOnClickListener { select(index) }
                }
                tabs += tab
                addView(tab, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
    }

    @SuppressLint("AccessibilityFocus")
    private fun select(index: Int) {
        val focused = tabs.indexOfFirst { it.isFocused }
        val spoken = tabs.indexOfFirst { it.createAccessibilityNodeInfo().isAccessibilityFocused }
        if (index != tab) {
            hideKeyboard()
            if (pending != null || pendingLaunch != null) cancel(R.string.model_cancelled)
        }
        tab = index
        pages.forEachIndexed { i, page -> page.isVisible = i == index }
        tabs.forEachIndexed { i, view ->
            val chosen = i % 2 == index
            view.isSelected = chosen
            view.typeface = if (chosen) ui.strong else ui.font
            view.setTextColor(if (chosen) ui.primaryText else ui.muted)
            (view.background as LayerDrawable).getDrawable(1).alpha = if (chosen) 255 else 0
        }
        // Keep keyboard and TalkBack focus on the tab when its page changes.
        val bar = tabs.subList(index * 2, index * 2 + 2)
        if (focused >= 0) bar[focused % 2].requestFocus()
        if (spoken >= 0) bar[spoken % 2].performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        if (index == 1) child.show()
    }

    private fun ControlViews.spaceAboveKeyboard(insets: WindowInsets): Int {
        if (!insets.isVisible(WindowInsets.Type.ime())) return Int.MAX_VALUE
        val bars = insets.getInsets(WindowInsets.Type.ime() or WindowInsets.Type.systemBars() or
            WindowInsets.Type.displayCutout())
        return dp(config.screenHeightDp) - bars.top - bars.bottom
    }

    private fun ControlViews.homePage(header: View, compose: View): View {
        val small = config.screenHeightDp < 720 || compact
        val landscape = config.screenWidthDp > config.screenHeightDp
        val shortLandscape = landscape && config.screenHeightDp < 480
        val showGreeting = !shortLandscape && (config.screenHeightDp >= 640 || config.fontScale <= 1.3f)
        val decoration = mutableListOf<View>()
        val controls = column().apply {
            if (showGreeting) {
                line(title(R.string.pip_greeting, if (small) 33 else 38).apply {
                    gravity = Gravity.CENTER
                    decoration.add(this)
                }, 0)
            }
            if (config.screenHeightDp >= 620 && config.fontScale <= 1.3f) {
                line(label(R.string.pip_intro, if (small) 16 else 18).apply {
                    gravity = Gravity.CENTER
                    decoration.add(this)
                }, 2)
            }
            line(compose, when {
                !showGreeting -> 0
                small -> 16
                else -> 30
            })
            line(status, 12)
            line(review)
            line(toggle, 16)
            line(summary, 4)
            setOnApplyWindowInsetsListener { _, insets ->
                val room = spaceAboveKeyboard(insets)
                val showArt = room >= dp(if (landscape) 280 else 460)
                decoration.forEach { it.isVisible = showArt }
                header.isVisible = showArt || room >= dp(310)
                toggle.isVisible = !insets.isVisible(WindowInsets.Type.ime())
                summary.isVisible = room >= dp(200)
                insets
            }
        }
        if (shortLandscape && config.screenWidthDp < 520) return page {
            line(header, 0)
            line(controls)
        }
        val portrait = PipPortrait(context)
        if (landscape) return page(980) {
            val sideHeader = config.screenHeightDp < 390
            if (!sideHeader) line(header, 0)
            portrait.background = shape(ink, 28)
            portrait.clipToOutline = true
            val art = if (sideHeader) column().apply {
                line(header, 0)
                addView(portrait, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
            } else portrait
            decoration.add(art)
            if (sideHeader) setPadding(paddingLeft, dp(8), paddingRight, dp(8))
            val body = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                val weight = if (narrowLandscape) 0.76f else 0.9f
                addView(art, LinearLayout.LayoutParams(0, MATCH_PARENT, weight).apply { marginEnd = dp(16) })
                addView(controls, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f).apply {
                if (!sideHeader) topMargin = dp(14)
            })
        }
        val top = Color.rgb(211, 231, 255)
        val sky = getColor(R.color.pip_blue)
        return page {
            clipToPadding = false
            line(header, 0)
            decoration.add(portrait)
            addView(portrait, LinearLayout.LayoutParams(MATCH_PARENT, dp(if (small) 84 else 180), 1f).apply {
                marginStart = -pageMargin()
                marginEnd = -pageMargin()
            })
            line(controls, 0)
            val fade = GradientDrawable().apply { orientation = GradientDrawable.Orientation.TOP_BOTTOM }
            background = fade
            portrait.addOnLayoutChangeListener { _, _, y, _, bottom, _, _, _, _ ->
                if (height > 0) fade.setColors(intArrayOf(top, sky, ink, ink),
                    floatArrayOf(0f, y.toFloat() / height, bottom.toFloat() / height, 1f))
            }
        }.apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, ink))
        }
    }

    private fun ControlViews.composer(): LinearLayout {
        val narrow = compact || narrowLandscape
        val hint = if (narrow) R.string.pip_short_prompt else R.string.pip_prompt
        goal = field(hint, R.id.model_prompt).apply {
            textSize = 18f
            background = null
            setPadding(dp(8), dp(10), dp(8), dp(10))
            imeOptions = (imeOptions and EditorInfo.IME_MASK_ACTION.inv()) or EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEND) {
                    if (ask.isEnabled && ask.isVisible) submit()
                    true
                } else false
            }
            onEdit { cancel(null) }
        }
        setup = button(R.string.control_model_setup, R.id.control_model, Color.WHITE).apply {
            setTextColor(primaryText)
            textSize = if (narrow) 14f else 15f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            compoundDrawablePadding = dp(6)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                if (narrow) null else icon(R.drawable.pip_model, mint), null, icon(R.drawable.model_expand, muted), null
            )
            setOnClickListener { startActivity(Intent(context, ModelSettings::class.java)) }
        }
        ask = iconButton(R.drawable.pip_send, R.string.pip_submit, mint, Color.WHITE).apply {
            id = R.id.model_ask
            setOnClickListener { submit() }
        }
        stop = iconButton(R.drawable.pip_stop, R.string.stop, rose, Color.WHITE).apply {
            id = R.id.model_stop
            visibility = View.GONE
            setOnClickListener { cancel(R.string.model_cancelled) }
        }
        val actions = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(setup, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(iconButton(R.drawable.pip_mic, R.string.pip_mic, Color.WHITE).apply {
                id = R.id.pip_mic
                setOnClickListener { listen() }
            })
            addView(ask)
            addView(stop)
        }
        return column().apply {
            setPadding(dp(12), dp(8), dp(12), dp(12))
            gravity = Gravity.CENTER_VERTICAL
            background = shape(Color.WHITE, 28).apply { setStroke(dp(1), stroke) }
            elevation = dp(3).toFloat()
            outlineAmbientShadowColor = mint
            outlineSpotShadowColor = muted
            line(goal, 0)
            line(actions, 8)
            setOnApplyWindowInsetsListener { _, insets ->
                val inline = spaceAboveKeyboard(insets) < dp(200)
                if (inline != (orientation == LinearLayout.HORIZONTAL)) {
                    orientation = if (inline) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                    setup.isVisible = !inline
                    goal.layoutParams = if (inline) LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                        else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    actions.layoutParams = if (inline) LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                        else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
                }
                insets
            }
        }
    }

    private fun settings() = startActivity(Intent(this, PipSettings::class.java))

    private fun togglePip() {
        val service = ControlService.connected ?: return accessSettings()
        cancel(null)
        if (service.showing) {
            service.hide()
            refresh()
        } else if (service.showHandle()) {
            moveTaskToBack(true)
        } else status.setText(R.string.control_unavailable)
    }

    private fun refresh() {
        val service = ControlService.connected
        toggle.setText(when {
            service == null -> R.string.pip_setup
            service.showing -> R.string.control_hide
            else -> R.string.control_show
        })
        val session = ModelSession.current
        setup.text = when {
            session == null && (narrowLandscape || resources.configuration.fontScale > 1.25f) -> getText(R.string.pip_model)
            session == null -> getText(R.string.control_model_setup)
            session.config.phone -> getText(R.string.provider_phone)
            else -> session.config.model
        }
        val sharing = when {
            service == null && session == null -> R.string.pip_setup_hint
            service == null -> R.string.pip_no_access
            session == null -> R.string.pip_manual
            agentVision -> R.string.pip_vision_mode
            agentScreenAccess -> R.string.pip_text_mode
            else -> R.string.pip_agent_off
        }
        val live = when {
            service == null -> null
            earlyPlanning && agentVision -> R.string.pip_early_vision_mode
            earlyPlanning -> R.string.pip_early_text_mode
            !agentLive -> null
            agentVision -> R.string.pip_live_vision_mode
            else -> R.string.pip_live_text_mode
        }
        summary.setText(live ?: sharing)
        ask.stateDescription = if (session != null) getText(sharing) else null
        findViewById<View>(R.id.pip_mic).stateDescription = if (live != null) summary.text else null
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(goal.windowToken, 0)
    }

    private fun listen() {
        if (!hasWindowFocus()) return
        hideKeyboard()
        listenWhenFocused = false
        val service = ControlService.connected ?: return accessSettings()
        cancel(null)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE)
        } else if (service.startListening()) {
            moveTaskToBack(true)
        } else status.setText(R.string.control_unavailable)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode != MICROPHONE) return
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            listenWhenFocused = true
            if (hasWindowFocus()) listen()
        } else status.setText(if (shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO))
            R.string.microphone_denied else R.string.pip_mic_off)
    }

    private fun submit() {
        if (!hasWindowFocus()) return
        val text = goal.text.toString()
        if (text.isBlank() || text.length > 512 || goal.text.hasAmbiguousFormatting()) {
            return cancel(R.string.model_invalid)
        }
        hideKeyboard()
        val service = ControlService.connected
        if (service == null) {
            if (ModelSession.current != null) requestPlan() else accessSettings()
            return
        }
        cancel(null)
        if (service.startGoal(text)) {
            goal.text.clear()
            moveTaskToBack(true)
        } else status.setText(R.string.control_unavailable)
    }

    private companion object {
        const val MICROPHONE = 1
        const val TAB = "tab"
    }

    override fun onResume() {
        super.onResume()
        refresh()
        if (tab == 1) child.show()
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (!::status.isInitialized) return
        if (focused) {
            refresh()
            if (listenWhenFocused) listen()
        } else if (pending != null || pendingLaunch != null) cancel(R.string.model_cancelled)
    }

    override fun onPause() {
        listenWhenFocused = false
        cancel(null)
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun cancel(reason: Int?) {
        pending?.invoke()
        pending = null
        pendingLaunch = null
        status.removeCallbacks(launch)
        status.removeCallbacks(expire)
        updateActions()
        review.visibility = View.GONE
        status.text = reason?.let { getString(it) }.orEmpty()
    }

    private val expire = Runnable { cancel(R.string.preview_expired) }

    private fun updateActions() {
        ask.isEnabled = pending == null
        ask.isVisible = pending == null && pendingLaunch == null
        stop.isVisible = !ask.isVisible
    }

    private fun requestPlan() {
        val session = ModelSession.current ?: return
        cancel(null)
        if (!hasWindowFocus() || goal.text.hasAmbiguousFormatting()) return cancel(R.string.model_invalid)
        val text = goal.text.toString()
        if (parseCommand(text) == Command.Stop) return cancel(R.string.stopped)
        if (!text.isVisibleValue(MAX_GOAL)) return cancel(R.string.model_invalid)
        if (!standaloneMessage(text)) return cancel(R.string.model_refused)
        val turn = AgentTurn(text, null, emptyList(), emptyList(), standalone = true)
        val stopRequest: () -> Unit
        val request: () -> PlannerResult
        if (session.config.isRealtime) {
            if (!session.config.isValid) return cancel(R.string.model_invalid)
            val channel = session.connectRealtime()
            stopRequest = channel::close
            request = { channel.use { it.next(turn) } }
        } else {
            val client = session.newRequest()
            stopRequest = client::cancel
            request = { client.next(turn) }
        }
        pending = stopRequest
        updateActions()
        status.text = getString(R.string.model_pending, session.config.model)
        worker.execute {
            if (ModelSession.current !== session) stopRequest()
            val result = request()
            runOnUiThread {
                if (stopRequest !== pending) return@runOnUiThread
                pending = null
                if (!hasWindowFocus() || ModelSession.current !== session || goal.text.toString() != text) {
                    return@runOnUiThread cancel(R.string.model_cancelled)
                }
                showReply(text, session, result)
            }
        }
    }

    // Only a named, built-in destination can be offered without screen controls.
    private fun AgentAction.Open.destination(text: String): Destination? {
        if (target != null) return null
        return Destination.entries.singleOrNull { page ->
            val labels = listOf(page.title, page.chineseName) + page.aliases
            (page.name.equals(app, true) || labels.any { it.equals(app, true) }) &&
                (labels.any(text::mentions) || text.contains(page.chineseName))
        }
    }

    private fun showReply(text: String, session: ModelSession, result: PlannerResult) {
        updateActions()
        val action = result.action
        val problem = result.problem()
        val cost = session.usage(this, result.usage)
        if (problem != null) {
            status.text = getString(R.string.model_with_cost, getString(problem), cost)
            return
        }
        val search = (action as? AgentAction.Search)?.request
        val permission = search?.agentDecision(text)
        val destination = when (action) {
            is AgentAction.Open -> action.destination(text)
            is AgentAction.Search -> search.takeIf { permission == Decision.DIRECT || permission == Decision.REVIEW }
            else -> null
        }
        if (destination == null) {
            status.text = when {
                action is AgentAction.Answer && isValidAnswer(action, null) -> action.text
                action == AgentAction.Inspect -> getString(R.string.agent_needs_screen)
                action == AgentAction.Blocked -> getString(R.string.agent_declined)
                else -> getString(R.string.model_with_cost, getString(R.string.model_format), cost)
            }
            return
        }
        val name = destination.displayName(this)
        val preview = if (destination is WebSearch) getString(R.string.web_search, name, destination.query)
            else getString(R.string.handoff_question, name)
        status.text = getString(R.string.model_with_cost, preview, cost)
        val shown = SystemClock.elapsedRealtime()
        pendingLaunch = {
            if (hasWindowFocus() && ModelSession.current === session && text == goal.text.toString() &&
                !goal.text.hasAmbiguousFormatting() &&
                SystemClock.elapsedRealtime() - shown in 0 until Session.LIFETIME_MS) {
                try {
                    startActivity(destination.intent(this))
                    status.setText(R.string.handoff_result)
                } catch (_: ActivityNotFoundException) {
                    status.text = getString(R.string.handoff_unavailable, name)
                } catch (_: SecurityException) {
                    status.setText(R.string.handoff_blocked)
                }
            } else cancel(R.string.preview_expired)
        }
        updateActions()
        if (permission == Decision.DIRECT && quickNavigation) {
            status.postDelayed(launch, SEARCH_PREVIEW_MS)
        } else {
            review.text = getString(R.string.model_open, name)
            review.visibility = View.VISIBLE
            status.postDelayed(expire, Session.LIFETIME_MS)
        }
    }
}
