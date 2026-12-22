package dev.freedive

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.LocaleManager
import android.app.assist.AssistStructure
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.service.voice.VisibleActivityInfo
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import dev.freedive.GuidePanel.Mode

class DiveService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        // Pip uses its own screen controls and never requests Android's assist data.
        val assist = if (BuildConfig.FLAVOR == "control") VoiceInteractionSession.SHOW_WITH_ASSIST else 0
        setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_SCREENSHOT or assist)
    }
}

class DiveSessions : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        if (BuildConfig.FLAVOR == "control") PromptGesture(this) else ScreenGuide(this)
}

private class PromptGesture(ctx: Context) : VoiceInteractionSession(ctx) {
    override fun onPrepareShow(args: Bundle?, flags: Int) {
        super.onPrepareShow(args, flags)
        setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, flags: Int) {
        super.onShow(args, flags)
        try {
            if (context.promptUnlocked()) startAssistantActivity(quickTileIntent(context))
        } finally {
            hide()
        }
    }
}

// A one-use, same-process handoff. The intent contains no labels.
private class AttachGuide(var attach: ((GuideActivity) -> Unit)?) : Binder()

// Android 12 has no visible-activity callbacks. Host the panel in a window that pauses on switch.
class GuideActivity : Activity() {
    internal var dismiss: (() -> Unit)? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        if (Build.VERSION.SDK_INT < 35) {
            @Suppress("DEPRECATION")
            window.setDecorFitsSystemWindows(false)
        }
    }

    override fun onResume() {
        super.onResume()
        val pending = intent.extras?.getBinder("guide") as? AttachGuide
        val attach = pending?.attach ?: return finish()
        pending.attach = null
        attach(this)
    }

    override fun onPause() {
        dismiss?.invoke()
        super.onPause()
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (!isTopResumedActivity) dismiss?.invoke()
    }
}

private data class Target(val label: String, val box: Rect?)

private fun AssistStructure.targets(display: Int?, occupied: MutableList<Rect>): List<Target> {
    if (windowNodeCount != 1) return emptyList()
    val window = getWindowNodeAt(0)
    if (display != null && window.displayId != display) return emptyList()
    val out = mutableListOf<Target>()
    var budget = 1500

    fun visit(node: AssistStructure.ViewNode, x: Int, y: Int, clip: Rect, depth: Int) {
        // Truncated trees could hide a second match.
        require(--budget >= 0 && depth < 64)
        if (node.visibility != View.VISIBLE || node.alpha <= 0f || node.transformation?.isIdentity == false) return

        val left = x + node.left
        val top = y + node.top
        val bounds = Rect(left, top, left + node.width, top + node.height)
        val complete = clip.contains(bounds)
        if (bounds.isEmpty || !bounds.intersect(clip)) return
        // Reserve geometry even for private fields and clipped labels. Never
        // inspect their contents or offer them as annotation targets.
        val excluded = node.isAssistBlocked || !node.isEnabled || node.autofillType != View.AUTOFILL_TYPE_NONE ||
            !node.autofillHints.isNullOrEmpty() || isGuideField(node.className, node.idEntry, node.inputType)
        if (excluded || node.childCount == 0 || node.isClickable) occupied.add(bounds)
        if (excluded) return
        val named = node.textIdEntry != null || node.isCheckable ||
            (node.isClickable && node.className == "android.widget.Button") ||
            (activityComponent?.packageName == "com.android.settings" && node.idEntry == "title")
        if (named && node.childCount == 0) {
            val label = guideLabel(node.text ?: node.contentDescription)
            if (label != null) {
                require(out.size < 128)
                // Count a clipped duplicate without using its partial rectangle as a target.
                out.add(Target(label, bounds.takeIf { complete }))
            }
        }
        for (i in 0 until node.childCount) {
            visit(node.getChildAt(i), left - node.scrollX, top - node.scrollY, bounds, depth + 1)
        }
    }
    visit(window.rootViewNode, window.left, window.top, Rect(window.left, window.top,
        window.left + window.width, window.top + window.height), 0)
    return out
}

/** One invocation, one snapshot. Screen labels are for guidance only. */
private class ScreenGuide(ctx: Context) : VoiceInteractionSession(ctx) {
    // The assistant window can inherit the device language instead of the app language.
    private val ui = if (Build.VERSION.SDK_INT >= 33) {
        val locales = ctx.getSystemService(LocaleManager::class.java).applicationLocales
        if (locales.isEmpty) context else context.createConfigurationContext(
            Configuration().apply { setLocales(locales) }
        )
    } else context
    private val voice = LocalVoice(ui)
    private val lock = ctx.getSystemService(KeyguardManager::class.java)
    private val power = ctx.getSystemService(PowerManager::class.java)
    private val usable get() = power.isInteractive && !lock.isKeyguardLocked
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (active && intent.action == Intent.ACTION_SCREEN_OFF) closeGuide()
        }
    }
    private val keyboard = ctx.getSystemService(InputMethodManager::class.java)
    private var active = false
    private var screenContextOff = false
    private var deadline = 0L
    private val current get() = active && usable && SystemClock.elapsedRealtime() < deadline &&
        VoiceInteractionService.isActiveService(context, ComponentName(context, DiveService::class.java))
    private var targets = emptyList<Target>()
    private var occupied = emptyList<Rect>()
    private var hint: GuideHint<Target>? = null
    private var source: ActivityId? = null
    private var checkingHost: ((AssistState) -> Unit)? = null
    private var visibleSource: ActivityId? = null
    private var awaitingVisibility: List<Target>? = null
    private var stopWatching: (() -> Unit)? = null
    private lateinit var panel: GuidePanel
    private val timeout = Runnable { if (active) closeGuide() }

    private fun show(mode: Mode) {
        panel.show(mode, targets.isNotEmpty())
        panel.input.setHint(when {
            screenContextOff -> R.string.guide_local_hint
            panel.entryOnly -> R.string.pill_ask
            panel.compact && mode == Mode.LABELS -> R.string.guide_short_filter
            panel.compact -> R.string.guide_short_prompt
            mode == Mode.LABELS -> R.string.guide_filter
            else -> R.string.guide_search_hint
        })
    }

    override fun onCreateContentView(): View {
        window?.window?.apply {
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            attributes = attributes.apply {
                fitInsetsTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                fitInsetsSides = WindowInsets.Side.all()
            }
        }
        panel = GuidePanel(ui)
        with(panel) {
            input.onEditorSubmit(EditorInfo.IME_ACTION_SEARCH) { submit() }
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (!active) return
                    if (!current) return closeGuide()
                    if (mode == Mode.LABELS) return updateChoices()
                    resetAction()
                    showPrompt()
                }
            })
            labels.setOnClickListener { toggleLabels() }
            speak.setOnClickListener { listen() }
            entry.speak.setOnClickListener { listen() }
            entry.submit.setOnClickListener { submit() }
            entry.options = ::showTools
            voicePill.options = ::showTools
            voicePill.cancel = {
                hint = null
                resetAction()
                showPrompt()
            }
            voicePill.type = { edit.performClick() }
            primary.setOnClickListener {
                if (!current) return@setOnClickListener closeGuide()
                if (mode == Mode.SUGGESTION) {
                    if (input.text.hasAmbiguousFormatting()) return@setOnClickListener closeGuide()
                    val destination = suggestedPage(input.text.toString()) ?: return@setOnClickListener closeGuide()
                    return@setOnClickListener review(DestinationReview.intent(context, destination))
                }
                submit()
            }
            edit.setOnClickListener {
                if (!current) return@setOnClickListener closeGuide()
                val replaceMark = mode == Mode.MARK
                resetAction()
                status.setText(R.string.guide_ready)
                input.requestFocus()
                if (replaceMark) input.selectAll()
                keyboard.showSoftInput(input, 0)
            }
            stop.setOnClickListener { closeGuide() }
            layer.setOnClickListener { closeGuide() }
        }
        return panel.layer
    }

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        if (checkingHost == null || showFlags != 0) setUiEnabled(true)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        if (checkingHost != null && showFlags == 0) return
        clear()
        if (!usable) return hide()
        // Android 12 may leave the assistant window open when the screen sleeps.
        val screenOffFilter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(screenOff, screenOffFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(screenOff, screenOffFilter)
        }
        deadline = SystemClock.elapsedRealtime() + Session.LIFETIME_MS
        active = true
        screenContextOff = userDisabledShowContext and SHOW_WITH_ASSIST != 0
        if (Build.VERSION.SDK_INT >= 32) {
            var watching = true
            val watcher = object : VisibleActivityCallback {
                override fun onVisible(activityInfo: VisibleActivityInfo) {
                    if (!watching || !active) return
                    val id = activityInfo.activityId
                    if (source != null && source != id) return closeGuide()
                    visibleSource = id
                    val labels = awaitingVisibility ?: return
                    awaitingVisibility = null
                    if (!current) return closeGuide()
                    showTargets(labels)
                }

                override fun onInvisible(activityId: ActivityId) {
                    if (watching && active && (source == null || source == activityId)) closeGuide()
                }
            }
            registerVisibleActivityCallback(context.mainExecutor, watcher)
            stopWatching = {
                watching = false
                unregisterVisibleActivityCallback(watcher)
            }
        }
        panel.entryOnly = true
        show(Mode.ASK)
        panel.status.setText(if (screenContextOff) R.string.guide_context_off else R.string.guide_intro)
        panel.layer.postDelayed(timeout, Session.LIFETIME_MS)
    }

    override fun onHandleAssist(state: AssistState) {
        // A disabled screen can supply a placeholder activity ID.
        if (!active || screenContextOff) return
        if (!current) return closeGuide()
        if (Build.VERSION.SDK_INT == 31 && stopWatching != null) {
            return checkingHost?.invoke(state) ?: closeGuide()
        }
        if (visibleSource != null && visibleSource != state.activityId) return closeGuide()
        val boxes = ArrayList<Rect>()
        val labels = try {
            if (source == null && state.count == 1 && state.isFocused) {
                state.assistStructure?.targets(panel.layer.display?.displayId, boxes).orEmpty()
            } else emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        }
        source = state.activityId
        occupied = boxes
        hint = null
        awaitingVisibility = null
        // Android can deliver the snapshot before the initial visibility callback.
        if (Build.VERSION.SDK_INT >= 32 && visibleSource == null && labels.isNotEmpty()) {
            awaitingVisibility = labels
        } else if (Build.VERSION.SDK_INT == 31 && labels.isNotEmpty()) {
            hostGuide(labels)
        } else showTargets(labels)
    }

    private fun hostGuide(labels: List<Target>) {
        val pending = AttachGuide { attachGuide(it, labels) }
        stopWatching = { pending.attach = null }
        try {
            setUiEnabled(false)
            startAssistantActivity(Intent(context, GuideActivity::class.java).putExtras(
                Bundle().apply { putBinder("guide", pending) }
            ))
        } catch (_: RuntimeException) {
            closeGuide()
        }
    }

    private fun attachGuide(host: GuideActivity, labels: List<Target>) {
        if (!current) {
            host.finish()
            return closeGuide()
        }
        host.dismiss = ::closeGuide
        stopWatching = {
            host.dismiss = null
            host.finish()
            (panel.layer.parent as? ViewGroup)?.removeView(panel.layer)
            setContentView(panel.layer)
        }
        (panel.layer.parent as? ViewGroup)?.removeView(panel.layer)
        host.setContentView(panel.layer)

        // The focused guide and the source behind it can arrive in either order.
        var first: Int? = null
        checkingHost = { state ->
            val isSource = source == state.activityId
            when {
                state.count != 2 || state.index !in 0..1 || state.index == first ||
                    state.assistStructure != null || state.isFocused == isSource -> closeGuide()
                first == null -> first = state.index
                else -> {
                    checkingHost = null
                    showTargets(labels)
                }
            }
        }
        try {
            // Recheck identity once, without another snapshot or screenshot.
            show(null, 0)
        } catch (_: RuntimeException) {
            closeGuide()
        }
    }

    private fun showTargets(labels: List<Target>) {
        targets = labels
        if (panel.mode == Mode.ANSWER) {
            // A local answer does not depend on the host's labels.
            show(Mode.ANSWER)
        } else if (targets.isEmpty()) {
            resetAction()
            panel.status.setText(R.string.guide_empty)
        } else {
            show(Mode.ASK)
            if (!voice.isListening) showPrompt()
        }
    }

    private fun showPrompt() {
        if (screenContextOff) return panel.status.setText(R.string.guide_context_off)
        val text = panel.input.text
        if (text.hasAmbiguousFormatting()) {
            hint = null
            return panel.status.setText(R.string.guide_help)
        }
        val input = text.toString()
        val draft = draftCommand(input, text.trailingCompositionStart())
        val review = when {
            isAppRequest(input) -> {
                hint = null
                requestedApp(input)?.let { ui.getString(R.string.guide_review_app, it) }
            }
            draft is Command.Timer -> ui.getString(R.string.guide_review_timer, durationLabel(draft.seconds))
            draft is Command.Launch -> when (val target = draft.destination) {
                is WebSearch -> ui.getString(R.string.web_search, target.site.label, target.query)
                is Destination -> ui.getString(R.string.guide_review, target.displayName(ui))
                is MapSearch -> ui.getString(R.string.guide_review_place, target.place)
                is CalendarDay -> ui.getString(R.string.guide_review_date, target.date)
            }
            else -> null
        }
        if (review != null && targets.isNotEmpty()) {
            hint = null
            panel.primary.setText(R.string.preview)
            panel.status.text = review
        } else panel.status.setText(when {
            text.isEmpty() -> R.string.guide_intro
            highlightDraft(draft) -> R.string.guide_match
            else -> R.string.guide_ready
        })
    }

    private fun draftCommand(text: String, composingFrom: Int = -1): Command? {
        if (hint?.accepts(text, composingFrom) == false) hint = null
        return guideCommand(text)
    }

    private fun highlightDraft(command: Command?): Boolean {
        panel.clearHighlight()
        val name = command.guideLabelName() ?: return false
        val target = targets.singleOrNull { it.label.equals(name, true) } ?: return false
        // A draft may invalidate an earlier hint but never creates one.
        if (hint?.target !== target) hint = null
        return target.box != null && panel.highlight(target.box, draft = true)
    }

    override fun onDirectActionsInvalidated(activityId: ActivityId) {
        if (active && source == activityId) closeGuide()
    }

    private fun toggleLabels() {
        if (!current) return closeGuide()
        val opening = panel.mode != Mode.LABELS && targets.isNotEmpty()
        hint = null
        resetAction()
        panel.input.text.clear()
        if (opening) {
            show(Mode.LABELS)
            updateChoices()
        } else showPrompt()
    }

    private fun updateChoices(offset: Int = 0) {
        if (!current) return closeGuide()
        if (panel.mode != Mode.LABELS) return
        val page = guideChoices(targets.map { it.label }, panel.input.text.toString(), offset)
        panel.displayChoices(page, ::updateChoices, ::highlightLabel)
    }

    // A discovered label can only point. It never enters the editor or parser.
    private fun highlightLabel(label: String) {
        if (!current) return closeGuide()
        if (panel.mode != Mode.LABELS) return
        val target = unique(label, R.string.guide_choose_exact) ?: return
        panel.input.text.clear()
        resetAction()
        if (mark(target)) panel.status.setText(R.string.guide_found)
    }

    private fun showTools() {
        if (!current) return closeGuide()
        dismissKeyboard()
        panel.entryOnly = false
        if (voice.isListening) {
            hint = null
            resetAction()
            showPrompt()
        } else show(panel.mode)
    }

    private fun listen() {
        if (!current) return closeGuide()
        resetAction()
        voice.language = VoicePreference.language
        if (!voice.isAvailable()) return voiceFailed(ui.getString(R.string.voice_absent))
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return voiceFailed(ui.getString(R.string.voice_disabled))
        }
        dismissKeyboard()
        panel.voicePill.begin()
        voice.start(panel.voicePill, {
            if (!current) return@start closeGuide()
            highlightDraft(draftCommand(it))
            panel.voicePill.partial(it)
        }, {
            if (!current) return@start closeGuide()
            panel.input.setText(it)
            submit()
        }, ::voiceFailed)
    }

    private fun voiceFailed(message: String) {
        if (!current) return closeGuide()
        hint = null
        resetAction()
        panel.status.text = message
        panel.showReply()
    }

    private fun submit() {
        if (!current) return closeGuide()
        handleCommand()
        if (active) panel.showReply()
    }

    private fun handleCommand() {
        if (voice.isListening) {
            hint = null
            resetAction()
            return panel.status.setText(R.string.stopped)
        }
        if (panel.input.text.hasAmbiguousFormatting()) {
            hint = null
            resetAction()
            return panel.status.setText(R.string.guide_help)
        }
        val input = panel.input.text.toString()
        val command = guideCommand(input)
        if (command == Command.Stop) return closeGuide()
        if (panel.mode == Mode.LABELS) return highlightLabel(input.trim())
        if (panel.mode == Mode.MARK) return
        resetAction()
        val previous = hint?.target
        hint = null
        if (screenContextOff) {
            val answer = builtInAnswer(ui, input) ?: return panel.status.setText(R.string.guide_context_off)
            return showAnswer(answer)
        }
        if (isAppRequest(input)) {
            val request = DestinationReview.appIntent(context, input)
                ?: return panel.status.setText(R.string.guide_help)
            return review(request)
        }
        if (command == null) screenAnnotation(input)?.let { mark ->
            if (targets.isEmpty()) return panel.status.setText(R.string.guide_empty)
            val target = mark.label?.let { unique(it, R.string.guide_missing) ?: return }
            dismissKeyboard()
            if (target != null && target.box == null) return panel.status.setText(R.string.guide_clipped)
            return panel.annotate(mark, target?.box, occupied)
        }
        if (command == null) builtInAnswer(ui, input)?.let { return showAnswer(it) }
        if (command == null || command is Command.Open) suggestedPage(input)?.let { destination ->
            if (targets.isEmpty()) return panel.status.setText(R.string.guide_empty)
            dismissKeyboard()
            show(Mode.SUGGESTION)
            panel.status.text = ui.getString(R.string.guide_suggestion, destination.example(ui))
            return
        }
        if (command is Command.Timer) return review(DestinationReview.intent(context, command))
        if (command is Command.Launch) return review(DestinationReview.intent(context, command.destination))
        val name = if (command == Command.FollowUp) previous?.label else command.guideLabelName()
        if (name == null) {
            panel.status.setText(if (command == Command.FollowUp) R.string.find_first else R.string.guide_help)
            return
        }
        val target = unique(name, R.string.guide_missing) ?: return
        if (command == Command.FollowUp && previous !== target) {
            panel.status.setText(R.string.guide_missing)
            return
        }
        if (!mark(target)) return
        if (command is Command.Guide) {
            hint = GuideHint(input, target)
            panel.status.setText(R.string.guide_found)
        } else panel.status.setText(R.string.guide_only)
    }

    private fun showAnswer(answer: String) {
        dismissKeyboard()
        show(Mode.ANSWER)
        panel.showAnswer(answer)
    }

    private fun suggestedPage(text: String): Destination? {
        val example = suggestCommand(text) { name ->
            targets.any { it.label.equals(name, true) }
        } ?: return null
        return (parseCommand(example) as? Command.Launch)?.destination as? Destination
    }

    private fun review(request: Intent) {
        if (targets.isEmpty()) return panel.status.setText(R.string.guide_empty)
        if (!current || !panel.layer.isAttachedToWindow || source == null) return closeGuide()
        try {
            // Replace a backgrounded review instead of resuming its canceled command.
            startAssistantActivity(request.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        } catch (_: ActivityNotFoundException) {
            return panel.status.setText(R.string.guide_review_failed)
        } catch (_: SecurityException) {
            return panel.status.setText(R.string.guide_review_failed)
        }
        closeGuide()
    }

    private fun unique(name: String, missing: Int): Target? {
        val matches = targets.filter { it.label.equals(name, ignoreCase = true) }
        val target = matches.singleOrNull()
        if (target == null) panel.status.setText(when {
            matches.isEmpty() -> missing
            panel.mode == Mode.LABELS -> R.string.guide_ambiguous
            else -> R.string.guide_duplicate
        })
        return target
    }

    private fun dismissKeyboard() {
        keyboard.hideSoftInputFromWindow(panel.input.windowToken, 0)
        panel.input.clearFocus()
    }

    private fun mark(target: Target): Boolean {
        dismissKeyboard()
        if (target.box != null && panel.highlight(target.box)) return true
        panel.status.setText(R.string.guide_clipped)
        return false
    }

    private fun resetAction() {
        voice.cancel()
        panel.voicePill.reset()
        show(Mode.ASK)
    }

    private fun clear() {
        if (active) context.unregisterReceiver(screenOff)
        active = false
        screenContextOff = false
        stopWatching?.invoke()
        stopWatching = null
        checkingHost = null
        source = null
        visibleSource = null
        awaitingVisibility = null
        targets = emptyList()
        occupied = emptyList()
        hint = null
        if (::panel.isInitialized) {
            resetAction()
            panel.layer.removeCallbacks(timeout)
            panel.input.text.clear()
            panel.status.text = ""
        }
    }

    private fun closeGuide() {
        clear()
        finish()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (active) closeGuide()
    }

    override fun onLockscreenShown() = closeGuide()

    override fun onHide() {
        clear()
        super.onHide()
    }

    override fun onDestroy() {
        clear()
        super.onDestroy()
    }
}
