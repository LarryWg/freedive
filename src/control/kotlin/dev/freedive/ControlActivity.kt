package dev.freedive

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import java.util.concurrent.Executors

class ControlActivity : Activity() {
    private lateinit var toggle: Button
    private lateinit var setup: Button
    private lateinit var summary: Button
    private lateinit var goal: EditText
    private lateinit var editor: LinearLayout
    private lateinit var dictation: VoicePill
    private lateinit var status: TextView
    private lateinit var ask: ImageButton
    private lateinit var review: Button
    private lateinit var stop: ImageButton
    private val worker = Executors.newSingleThreadExecutor()
    private var pending: (() -> Unit)? = null
    private var pendingLaunch: (() -> Unit)? = null
    private var listenWhenFocused = false
    private lateinit var home: ChatHome
    private val chatSettings by lazy { getSharedPreferences("freedive.chat", MODE_PRIVATE) }
    private var dictating: LocalVoice? = null
    private var dark = false
    private val mode get() = when {
        chatSettings.getBoolean("chatOnly", false) -> ChatMode.TEXT
        pipWorkspace == PipWorkspace.BACKGROUND -> ChatMode.BACKGROUND
        else -> ChatMode.WATCH
    }
    private val updateChat: () -> Unit = {
        home.render()
        refresh()
    }
    private val launch = Runnable {
        if (!review.isVisible && (!quickNavigation || !status.fullyReadable())) {
            review.isVisible = pendingLaunch != null
            return@Runnable
        }
        val action = pendingLaunch
        cancel(null)
        action?.invoke()
    }

    override fun onCreate(state: Bundle?) {
        applyPipTheme()
        super.onCreate(state)
        if (showPipSetup()) return
        dark = pipDark
        preparePipWindow()
        ChatTasks.connect(this)
        home = ChatHome(this, ::changeMode, ::openChat, ::stopTask)
        with(ControlViews(this)) {
            toggle = button(R.string.pip_setup, R.id.control_toggle, surface).apply {
                minHeight = dp(48)
                textSize = 15f
                setTextColor(mint)
                val edge = dp(if (compact) 12 else 22)
                setPadding(edge, dp(10), edge, dp(10))
                compoundDrawablePadding = dp(8)
                background = ripple(surface, 26)
                setOnClickListener {
                    when {
                        mode != ChatMode.TEXT -> togglePip()
                        ModelSession.current == null -> chooseModel()
                        else -> openChat(null, !ChatTasks.privateMode)
                    }
                }
            }
            summary = button(R.string.pip_setup_hint, R.id.control_model_status, ink).apply {
                typeface = font
                textSize = 13f
                setTextColor(muted)
                setOnClickListener {
                    when {
                        ModelSession.current == null -> chooseModel()
                        mode != ChatMode.TEXT -> startActivity(Intent(this@ControlActivity, ScreenSharing::class.java))
                        else -> settings()
                    }
                }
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
                doAfterTextChanged {
                    isVisible = !it.isNullOrEmpty()
                    if (isVisible) home.follow()
                }
            }
            val composer = composer()
            setContentView(home.layout(setup, toggle, summary, composer, status, review))
        }
    }

    private fun ControlViews.composer(): View {
        goal = field(mode.prompt, R.id.model_prompt).apply {
            textSize = 16f
            background = null
            setPadding(dp(10), dp(10), dp(6), dp(10))
            isSingleLine = false
            maxLines = when {
                config.screenHeightDp < 520 -> 2
                compact -> 3
                else -> 5
            }
            imeOptions = (imeOptions and EditorInfo.IME_MASK_ACTION.inv()) or EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEND) {
                    if (ask.isEnabled && ask.isVisible) submit()
                    true
                } else false
            }
            onEdit { cancel(null) }
        }
        setup = button(R.string.control_model_setup, R.id.control_model, ink).apply {
            setTextColor(primaryText)
            textSize = if (compact) 15f else 16f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, icon(R.drawable.model_expand, muted), null)
            setOnClickListener { chooseModel() }
        }
        ask = iconButton(R.drawable.pip_send, R.string.pip_submit, mint, if (dark) ink else Color.WHITE).apply {
            id = R.id.model_ask
            setOnClickListener { submit() }
        }
        stop = StopButton(context).apply {
            id = R.id.model_stop
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            contentDescription = getString(R.string.stop)
            visibility = View.GONE
            setOnClickListener { stopTask() }
        }
        editor = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(6), dp(4))
            addView(goal, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(iconButton(R.drawable.pip_mic, R.string.pip_mic, card).apply {
                id = R.id.pip_mic
                setOnClickListener { listen() }
            })
            addView(ask)
            addView(stop)
        }
        dictation = VoicePill(context, PillColors(card, stroke, primaryText, muted, mint), embedded = true).apply {
            cancel = { stopTask() }
            type = {
                this@ControlActivity.cancel(null)
                goal.requestFocus()
                goal.post { getSystemService(InputMethodManager::class.java).showSoftInput(goal, 0) }
            }
        }
        updateActions()
        return FrameLayout(context).apply {
            background = shape(card, 30).apply { setStroke(dp(1), stroke) }
            elevation = dp(3).toFloat()
            outlineAmbientShadowColor = mint
            outlineSpotShadowColor = muted
            minimumHeight = dp(56)
            clipChildren = false
            addView(editor)
            addView(dictation, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, WRAP_CONTENT,
                Gravity.CENTER_VERTICAL))
        }
    }

    private fun stopTask() {
        if (dictation.isVisible) {
            cancel(null)
            if (!ChatTasks.active) return
        }
        if (ChatTasks.active) {
            ControlService.connected?.collapse()
            ChatTasks.cancel()
        } else cancel(R.string.model_cancelled)
    }

    private fun openChat(id: String?, temporary: Boolean) {
        if (ChatTasks.active) {
            status.setText(R.string.chat_task_interrupt)
            return
        }
        cancel(null)
        goal.text.clear()
        hideKeyboard()
        ChatTasks.select(id, temporary)
        home.follow()
    }

    private fun changeMode(next: ChatMode) {
        if (ChatTasks.active) return
        cancel(null)
        if (next == ChatMode.BACKGROUND) {
            choosePipDisplay { selection ->
                if (selection != null) chatSettings.edit { putBoolean("chatOnly", false) }
                refresh()
            }
        } else {
            chatSettings.edit { putBoolean("chatOnly", next == ChatMode.TEXT) }
            if (next == ChatMode.WATCH) {
                ControlService.connected?.takeIf { it.background != null }?.collapse()
                pipWorkspace = PipWorkspace.SCREEN
            }
            refresh()
        }
    }

    private fun chooseModel() = startActivity(Intent(this, ModelSettings::class.java))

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
        val session = ModelSession.current
        val chat = mode == ChatMode.TEXT
        val compact = resources.configuration.run { screenWidthDp < 380 || fontScale > 1.25f }
        val compactSetup = !chat && service == null && compact
        toggle.setText(when {
            chat && session == null -> R.string.chat_ask_model
            chat && ChatTasks.privateMode -> R.string.chat_new
            chat -> R.string.chat_private
            compactSetup -> R.string.pip_phone_settings
            service == null -> R.string.pip_setup
            service.showing -> R.string.control_hide
            else -> R.string.control_show
        })
        toggle.contentDescription = if (compactSetup) getString(R.string.pip_setup) else null
        val icon = when {
            chat && session == null -> R.drawable.pip_model
            chat && ChatTasks.privateMode -> R.drawable.chat_new
            chat -> R.drawable.chat_private
            service == null -> R.drawable.pip_access
            else -> R.drawable.chat_star
        }
        toggle.setCompoundDrawablesRelativeWithIntrinsicBounds(
            ContextCompat.getDrawable(this, icon)?.mutate()?.apply { setTint(toggle.currentTextColor) }, null, null, null)
        setup.text = when {
            session == null && compact -> getText(R.string.pip_model)
            session == null && chat -> getText(R.string.control_name)
            session == null -> getText(R.string.chat_ask_model)
            session.config.phone -> getText(R.string.provider_phone)
            else -> session.config.model
        }
        setup.contentDescription = if (session == null) getString(R.string.control_model_setup) else session.description(this)
        val sharing = when {
            service == null -> when {
                session == null -> R.string.pip_setup_hint
                session.config.phone -> R.string.model_on_phone
                else -> R.string.pip_no_access
            }
            session == null -> R.string.pip_manual
            agentVision -> R.string.pip_vision_mode
            agentScreenAccess -> R.string.pip_text_mode
            else -> R.string.pip_agent_off
        }
        val live = when {
            service == null -> null
            session != null && !session.config.isRealtime && followUpVoiceEnabled -> when {
                agentVision -> R.string.pip_hands_free_images
                agentScreenAccess -> R.string.pip_hands_free_text
                else -> R.string.pip_hands_free_goal
            }
            earlyPlanning && agentVision -> R.string.pip_early_vision_mode
            earlyPlanning -> R.string.pip_early_text_mode
            !agentLive -> null
            agentVision -> R.string.pip_live_vision_mode
            else -> R.string.pip_live_text_mode
        }
        summary.setText(when {
            !chat -> live ?: sharing
            session == null -> R.string.pip_setup_hint
            session.config.phone -> R.string.model_on_phone
            else -> R.string.chat_mode_hint
        })
        if (ChatTasks.privateMode) summary.text = getString(R.string.chat_private_badge, summary.text)
        goal.setHint(if (compact) R.string.screen_hint else mode.prompt)
        home.refresh(mode)
        updateActions()
        ask.stateDescription = if (session != null) summary.text else null
        findViewById<View>(R.id.pip_mic).apply {
            contentDescription = getString(if (chat) R.string.chat_voice else R.string.pip_mic)
            stateDescription = if (!chat && live != null) summary.text else null
        }
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(goal.windowToken, 0)
    }

    internal fun listen(voice: LocalVoice = LocalVoice(applicationContext)) {
        if (!hasWindowFocus()) return
        hideKeyboard()
        listenWhenFocused = false
        cancel(null)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE)
        } else if (mode == ChatMode.TEXT || ChatTasks.active && mode == ChatMode.BACKGROUND) {
            if (!voice.isAvailable()) return cancel(R.string.voice_absent)
            voice.language = VoicePreference.language
            dictating = voice
            dictation.begin(getString(R.string.voice_listening))
            home.listening(true)
            updateActions()
            dictation.afterStopIsVisible({
                if (dictating !== voice || !hasWindowFocus() || !dictation.isShown) return@afterStopIsVisible
                voice.start(dictation, { dictation.partial(it) }, { words ->
                    val draft = goal.text.toString().trimEnd()
                    goal.setText(if (draft.isEmpty()) words else "$draft $words")
                    goal.setSelection(goal.length())
                }, { error ->
                    cancel(null)
                    status.text = error
                })
            }, { if (dictating === voice) cancel(R.string.voice_error_start) })
        } else {
            val service = ControlService.connected ?: return accessSettings()
            if (!service.startListening(voice)) status.setText(R.string.control_unavailable)
            else if (!moveTaskToBack(true)) {
                service.showHandle()
                status.setText(R.string.control_unavailable)
            }
        }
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
        val text = message()
        if (text.isBlank() || text.length > MAX_GOAL || goal.text.hasAmbiguousFormatting()) {
            return cancel(R.string.model_invalid)
        }
        hideKeyboard()
        val service = ControlService.connected
        if (mode == ChatMode.TEXT || service == null && mode == ChatMode.WATCH) {
            if (ModelSession.current != null) requestPlan() else chooseModel()
            return
        }
        cancel(null)
        if (service == null) return accessSettings()
        if (ChatTasks.active && parseCommand(text.trim()) == Command.Stop) {
            goal.text.clear()
            return stopTask()
        }
        if (mode == ChatMode.BACKGROUND && ModelSession.current == null) return chooseModel()
        if (service.startGoal(text, service.replacementContext())) {
            goal.clearFocus()
            goal.text.clear()
            if (mode == ChatMode.WATCH) moveTaskToBack(true)
        } else status.setText(R.string.control_unavailable)
    }

    private fun message() = goal.text.toString().replace("\r\n", " ").replace('\n', ' ')

    private companion object {
        const val MICROPHONE = 1
    }

    override fun onStart() {
        super.onStart()
        if (::status.isInitialized) ControlService.connected?.chatVisible = true
    }

    override fun onStop() {
        if (::status.isInitialized) ControlService.connected?.chatVisible = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (!::status.isInitialized) return
        if (dark != pipDark) return recreate()
        ChatTasks.observe(updateChat)
        updateChat()
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (!::status.isInitialized) return
        if (focused) {
            refresh()
            if (listenWhenFocused) listen()
        } else if (dictation.isVisible) cancel(null)
        else if (pending != null || pendingLaunch != null) cancel(R.string.model_cancelled)
    }

    override fun onPause() {
        listenWhenFocused = false
        if (::status.isInitialized) {
            ChatTasks.remove(updateChat)
            home.pause()
            cancel(null)
        }
        super.onPause()
    }

    override fun onDestroy() {
        if (::home.isInitialized) home.dispose()
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun cancel(reason: Int?) {
        dictating?.cancel()
        dictating = null
        if (dictation.isVisible) {
            dictation.reset()
            home.listening(false)
        }
        if (pending != null || pendingLaunch != null) home.render()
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
        editor.isVisible = !dictation.isVisible
        ask.isEnabled = pending == null && !goal.text.isNullOrBlank()
        ask.alpha = if (ask.isEnabled) 1f else 0.45f
        val redirect = ChatTasks.active && mode != ChatMode.TEXT
        ask.isVisible = pending == null && pendingLaunch == null && dictating == null &&
            (!ChatTasks.active || redirect && ask.isEnabled)
        ask.contentDescription = getString(if (redirect) R.string.pip_redirect else R.string.pip_submit)
        stop.isVisible = !ask.isVisible || ChatTasks.active
    }

    private fun requestPlan() {
        val session = ModelSession.current ?: return
        cancel(null)
        if (!hasWindowFocus() || goal.text.hasAmbiguousFormatting()) return cancel(R.string.model_invalid)
        val text = message()
        if (parseCommand(text) == Command.Stop) return cancel(R.string.stopped)
        if (!text.isVisibleValue(MAX_GOAL)) return cancel(R.string.model_invalid)
        if (!standaloneMessage(text)) return cancel(R.string.model_refused)
        if (mode != ChatMode.TEXT && text.asksAboutScreen()) return cancel(R.string.agent_ask_over_app)
        val chat = mode == ChatMode.TEXT
        val turn = AgentTurn(text, null, emptyList(), emptyList(), standalone = true, chatOnly = chat,
            previous = if (chat) ChatTasks.chatContext() else null)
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
        home.render(text)
        updateActions()
        status.text = getString(R.string.model_pending, session.config.model)
        worker.execute {
            if (ModelSession.current !== session) stopRequest()
            val result = request()
            runOnUiThread {
                if (stopRequest !== pending) return@runOnUiThread
                pending = null
                if (!hasWindowFocus() || ModelSession.current !== session || message() != text) {
                    return@runOnUiThread cancel(R.string.model_cancelled)
                }
                if (mode == ChatMode.TEXT && chat && result.problem() == null) {
                    val reply = result.action
                    if (reply is AgentAction.Answer && isValidAnswer(reply, null)) {
                        goal.text.clear()
                        if (!ChatTasks.chat(text, reply.text)) status.text = reply.text
                    } else {
                        updateActions()
                        status.setText(R.string.chat_hint_action)
                    }
                } else if (chat == (mode == ChatMode.TEXT)) {
                    showReply(text, session, result)
                } else cancel(R.string.model_cancelled)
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
        val destination = when (action) {
            is AgentAction.Open -> action.destination(text)
            is AgentAction.Search -> search
            else -> null
        }
        val permission = destination?.handoffDecision(text)
        if (destination == null || permission == Decision.MANUAL) {
            status.text = when {
                action is AgentAction.Answer && isValidAnswer(action, null) -> action.text
                action == AgentAction.Inspect -> getString(R.string.agent_ask_over_app)
                action is AgentAction.Blocked -> getString(action.reason?.message ?: R.string.agent_declined)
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
            if (hasWindowFocus() && ModelSession.current === session && text == message() &&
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
        review.text = getString(R.string.model_open, name)
        status.postDelayed(expire, Session.LIFETIME_MS)
        if (permission == Decision.DIRECT && quickNavigation) {
            val proposal = pendingLaunch
            status.doOnPreDraw {
                if (pendingLaunch !== proposal) return@doOnPreDraw
                val delay = searchPreviewTime(SystemClock.elapsedRealtime() - shown)
                if (delay == null || !status.fullyReadable()) review.isVisible = true
                else status.postDelayed(launch, delay)
            }
        } else {
            review.visibility = View.VISIBLE
        }
    }
}
