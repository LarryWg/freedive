package dev.freedive

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock.elapsedRealtime
import android.view.MotionEvent
import android.view.WindowManager

private const val MAX_RUN_MS = 240_000L
private const val SETTLE_MS = 4_500L
private const val LAUNCH_MS = 12_000L
private const val SEARCH_LOAD_MS = 2_400L
private const val APPROVAL_MS = 25_000L
private const val TEACH_SETTLE_MS = 600L
private const val TEACH_TYPING_MS = 1_500L
private const val TEACH_TOUCH_MS = 3_000L

// One user goal per instance. No callback survives Stop or a new run.
internal class AgentRun(
    private val service: ControlService,
    private val manager: WindowManager,
    private val model: ModelSession,
    private val goal: String,
    private val originWindow: Int?,
    listening: ListeningState? = null,
    readyStrip: AgentStrip? = null,
    private val previous: PreviousExchange? = null,
    private val call: LiveConversation.Delegation? = null,
    private val voiceSource: SelectionSource? = null,
    saved: List<RoutineStep> = emptyList()
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val tree get() = service.tree
    private val journal = AgentJournal()
    private var lastIssue = R.string.agent_stuck
    private val ink = PipInkOverlay(service) { fail(R.string.agent_paper_lost) }
    private val answer = AnswerOverlay(service, manager)
    private val strip = (readyStrip ?: AgentStrip(service, manager)).apply {
        outside = this@AgentRun::outside
        onBoundsChange = ink::onBoundsChange
    }
    private val began = elapsedRealtime()
    private val started = System.currentTimeMillis()
    private var recorded = false
    private val draft = wantsEmailDraft(goal)
    private val consent = service.agentScreenAccess
    private val sharing = consent && !draft
    private var observing = false
    private val vision = sharing && service.agentVision
    private val live = sharing && service.agentLive
    private var channel = listening?.channel
    private var prepared = listening?.prepared
    private var feed: LiveFeed? = null
    private val quick = service.quickNavigation
    // Teach mode points and explains. The user performs every step.
    private val teach = call == null && !draft && (service.teachMode || wantsTeach(goal))
    private var steps = 0
    private var lesson: AgentScreen? = null
    private var lessonStep = ""
    private var plannedAt = 0L
    private var touchedAt = 0L
    @Volatile private var waited = 0L
    @Volatile private var waitingSince = 0L
    @Volatile private var apps: List<LaunchableApp> = emptyList()
    private var namedApps: List<String> = emptyList()
    private var launched: LaunchableApp? = null
    private var client: PlannerClient? = null
    private var source: SelectionSource? = null
    private var startingApp: String? = null
    private var currentSearch: PendingSearch? = null
    private var availableApps: List<String> = emptyList()
    private var navigatedInApp = false
    private var screen: AgentScreen? = null
    // A local approval check never grants the model access to the previous app.
    private var launchReview: ControlScreen? = null
    private val checkedScreen get() = screen?.source ?: launchReview
    private var plannedWithImage = false
    private var output: ControlTarget? = null
    private var phase = Phase.STARTING
    private var reviewingLaunch = false
    private var changedDestination = false
    private var pendingClick = false
    private var changeWait: Runnable? = null
    private var refreshing = false
    private var changedAgain = false
    @Volatile private var generation = 0L
    @Volatile private var active = true
    // Saved steps run locally until one no longer matches. The model continues from there. A lesson never acts.
    private val routine = ArrayDeque(if (call == null && !teach) saved else emptyList())
    private val routineSize = routine.size
    private var routineStep: String? = null

    private enum class Phase { STARTING, OBSERVING, PLANNING, PREVIEW, REVIEW, PAUSED, ACTING, CHECKING, WAITING, FINISHED }

    private fun text(id: Int, vararg args: Any) = service.getString(id, *args)
    private val heading get() = routineStep ?: if (call != null) text(R.string.call_title)
        else if (live) text(R.string.agent_live_active, model.config.model.removePrefix("realtime/"))
        else model.config.model
    private val pauseButton get() = if (call == null) R.string.pause else R.string.stop
    private fun valid() = active && ModelSession.current === model && service.agentScreenAccess == consent &&
        (!vision || service.agentVision) && (!live || service.agentLive) && runTime() < MAX_RUN_MS

    // Time spent waiting for the user in teach mode doesn't count toward the run limit.
    private fun runTime(): Long {
        val now = elapsedRealtime()
        return now - began - waited - waitingSince.let { if (it == 0L) 0L else now - it }
    }

    private val limit = Runnable { fail(R.string.agent_limit) }

    private fun connect() {
        if (!model.config.isValid) return
        if (model.config.isRealtime && channel == null) channel = model.connectRealtime()
        if (vision || live) {
            feed = LiveFeed(service, model, channel.takeIf { live }, {
                if (observing || live) fail(R.string.agent_focus) else feed?.follow(null)
            }, task = true)
        }
    }

    private fun disconnect() {
        prepared?.cancel()
        prepared = null
        feed?.close()
        feed = null
        channel?.close()
        channel = null
    }

    private fun outside(event: MotionEvent) {
        if (teach && active) {
            touchedAt = elapsedRealtime()
            if (phase == Phase.WAITING) userActed(TEACH_SETTLE_MS)
            return
        }
        // Accessibility gestures can arrive from Android's virtual device (-1) or device 0.
        val own = pendingClick && event.deviceId in -1..0 && event.getToolType(0) == MotionEvent.TOOL_TYPE_UNKNOWN
        if (!own && !ink.touching) service.showHandle()
    }

    fun start() {
        strip.show()
        if (!validAgentGoal(goal)) return fail(R.string.model_refused)
        service.watchContent(false)
        if (teach) {
            prepared?.cancel()
            prepared = null
        }
        connect()
        main.postDelayed(limit, MAX_RUN_MS)
        strip.update(PipMood.THINKING, heading, text(R.string.agent_starting))
        startWhenReady()
    }

    // Look up apps locally only after the model asks to inspect or launch.
    private fun withDirectory(ready: () -> Unit) {
        if (apps.isNotEmpty()) return ready()
        read({ service.agentDirectory().entries() }) { entries ->
            if (!guard()) return@read
            apps = entries
            if (sharing) namedApps = entries.namedApps(service, goal)
            ready()
        }
    }

    private fun startWhenReady() {
        read(tree::sessionSource, ::startFrom)
    }

    private fun startFrom(current: SelectionSource?) {
        if (current == null || !strip.visible) {
            if (elapsedRealtime() - began > 3200) return fail(R.string.screen_unavailable)
            return later(48, ::startWhenReady)
        }
        if ((originWindow != null && current.windowId != originWindow) ||
            (voiceSource != null && current != voiceSource)) return fail(R.string.agent_focus)
        source = current
        startingApp = current.packageName
        phase = Phase.OBSERVING
        if (tree.isSettings(current)) return plan(null)
        if (live || call != null && sharing || teach && sharing) {
            service.watchContent(true)
            if (prepared == null) {
                read({ tree.agentObservation(current, ::valid)?.screen }) { snapshot ->
                    if (!guard()) return@read
                    if (snapshot == null || snapshot.requiresPerson()) return@read plan(null)
                    observing = true
                    ready(current, snapshot.forAgent(appName(current.packageName)))
                }
                return
            }
        }
        plan(null)
    }

    private fun later(delay: Long, work: () -> Unit) {
        val token = generation
        main.postDelayed({ if (active && generation == token) work() }, delay)
    }

    private fun <T> read(work: () -> T, reply: (T) -> Unit) {
        val token = generation
        service.reads.execute {
            if (!active || token != generation) return@execute
            val result = runCatching(work)
            main.post {
                if (active && token == generation) {
                    result.fold(reply) { fail(R.string.agent_focus) }
                }
            }
        }
    }

    private val verify = Runnable {
        if (!active) {
            source?.let { if (!service.sameWindow(it.windowId)) service.showHandle() }
        } else if (teach && phase == Phase.WAITING) {
            userActed(TEACH_SETTLE_MS)
        } else if (phase !in setOf(Phase.STARTING, Phase.CHECKING) && !pendingClick && !focused()) {
            if (teach && phase != Phase.PAUSED && valid() && strip.visible) relearn() else fail(R.string.agent_focus)
        }
    }

    fun checkWindow() {
        if (source != null && !main.hasCallbacks(verify)) main.postDelayed(verify, 90)
    }

    // An event wakes one pending check. Slow or silent apps still get a bounded fallback.
    private fun afterChange(timeout: Long, work: () -> Unit) {
        val token = generation
        changeWait?.let(main::removeCallbacks)
        val next = Runnable {
            changeWait = null
            if (active && token == generation) work()
        }
        changeWait = next
        main.postDelayed(next, timeout)
    }

    fun screenChanged(windowId: Int, window: Boolean, edited: Boolean = false) {
        if (!active || phase == Phase.PAUSED) return
        if (teach && phase == Phase.WAITING) {
            if (window || edited || elapsedRealtime() - touchedAt < TEACH_TOUCH_MS) {
                userActed(if (edited) TEACH_TYPING_MS else TEACH_SETTLE_MS)
            }
            return
        }
        if (teach && edited && phase in setOf(Phase.OBSERVING, Phase.PLANNING, Phase.PREVIEW, Phase.ACTING)) return relearn()
        if (edited && phase == Phase.STARTING && windowId == originWindow) return fail(R.string.agent_focus)
        if (!observing && launchReview == null && phase != Phase.CHECKING) {
            if (edited && windowId == source?.windowId) return fail(R.string.agent_focus)
            feed?.changed(windowId)
            return
        }
        if (source == null) return
        if (windowId != source?.windowId && !(window && phase == Phase.CHECKING)) return
        if (edited && phase != Phase.CHECKING) return fail(R.string.agent_focus)
        feed?.changed(windowId)
        changeWait?.let {
            main.removeCallbacks(it)
            changeWait = null
            main.post(it)
            return
        }
        if (phase != Phase.PLANNING && phase != Phase.PREVIEW && phase != Phase.REVIEW) return
        if (refreshing) changedAgain = true
        else if (!main.hasCallbacks(refresh)) main.postDelayed(refresh, 48)
    }

    private val refresh: Runnable = Runnable {
        val origin = source ?: return@Runnable
        val previous = checkedScreen ?: return@Runnable
        if (!active || phase != Phase.PLANNING && phase != Phase.PREVIEW && phase != Phase.REVIEW) return@Runnable
        refreshing = true
        read({ tree.agentSnapshot(origin, ::valid) }) { fresh ->
            refreshing = false
            if (source != origin || checkedScreen !== previous) return@read
            if (phase != Phase.PLANNING && phase != Phase.PREVIEW && phase != Phase.REVIEW) return@read
            if (fresh?.requiresPerson() == true) return@read fail(R.string.agent_challenge)
            if (teach && fresh != null && previous.editorSizes != fresh.editorSizes) return@read relearn()
            if (fresh != null && (previous.editorSizes != fresh.editorSizes ||
                    phase == Phase.REVIEW && !previous.matchesReview(fresh, reviewingLaunch))) return@read fail(R.string.agent_focus)
            if (changedAgain) {
                changedAgain = false
                screenChanged(origin.windowId, false)
            }
        }
    }

    // Reading another app's root can block. Check its package on the read executor.
    private fun focused() = valid() && strip.visible && source != null && tree.activeWindowId() == source?.windowId

    private fun guard(): Boolean {
        if (focused()) return true
        fail(R.string.agent_focus)
        return false
    }

    private fun appName(pkg: String) = launched?.takeIf { it.packageName == pkg }?.label
        ?: apps.singleOrNull { it.packageName == pkg }?.label
        ?: service.appLabel(pkg)

    private fun observe(since: Long = elapsedRealtime()) {
        if (!guard()) return
        phase = Phase.OBSERVING
        val current = source ?: return fail(R.string.agent_focus)
        if (!observing) return plan(null)
        read({ tree.agentObservation(current, ::valid)?.screen?.forAgent(appName(current.packageName)) }) { fresh ->
            if (!guard()) return@read
            if (fresh == null) {
                if (elapsedRealtime() - since < 1200L) afterChange(160) { observe(since) }
                else fail(R.string.agent_private)
                return@read
            }
            if (fresh.source.requiresPerson()) return@read fail(R.string.agent_challenge)
            ready(current, fresh)
        }
    }

    private fun ready(current: SelectionSource, fresh: AgentScreen, retryBusy: Boolean = true) {
        if (!guard()) return
        screen = fresh
        if (finishSearch(fresh)) return
        if (vision && fresh.source.visionSafe && routine.isEmpty()) {
            feed?.imageFor(fresh)?.let { return plan(it) }
            feed?.follow(null)
            val token = generation
            val onBusy: (() -> Unit)? = if (!retryBusy) null else ({
                if (active && token == generation) later(550) {
                    if (!guard()) return@later
                    read({ tree.agentObservation(current, ::valid)?.screen }) { after ->
                        if (!guard()) return@read
                        if (after == null || !fresh.source.canRefresh(after)) return@read fail(R.string.agent_focus)
                        ready(current, after.forAgent(fresh.app), retryBusy = false)
                    }
                }
            })
            service.agentImage(current, onBusy) { image ->
                if (!active || token != generation || !guard()) return@agentImage
                if (image == null) return@agentImage plan(null)
                read({ tree.agentObservation(current, ::valid) }) check@{ result ->
                    if (!guard()) return@check
                    val after = result?.screen ?: return@check fail(R.string.agent_private)
                    if (after.requiresPerson()) return@check fail(R.string.agent_challenge)
                    if (!fresh.source.canRefresh(after)) return@check fail(R.string.agent_focus)
                    if (!result.retried && fresh.canShareImage(after)) plan(image)
                    else {
                        screen = after.forAgent(fresh.app)
                        plan(null)
                    }
                }
            }
        } else plan(null)
    }

    private fun plan(image: String?) {
        if (!guard()) return
        if (!journal.nextTurn()) return fail(R.string.agent_limit)
        phase = Phase.PLANNING
        plannedAt = elapsedRealtime()
        if (replay()) return
        plannedWithImage = image != null
        // A goal-only turn must also leave the Realtime side channel paused.
        feed?.follow(if (observing) source?.takeUnless(tree::isSettings)?.windowId else null)
        screen?.let { journal.rememberSelection(it, goal, namedApps) }
        val checkNumber = output?.let { screen?.source?.targets?.contains(it) } == true
        val turn = AgentTurn(goal, screen, journal.history, namedApps, journal.feedback, image,
            checkNumber, journal.progressed, previous = previous, availableApps = availableApps,
            keyboard = screen != null && service.keyboardVisible(onFailure = false), delegated = call != null, teach = teach)
        val early = prepared
        val status = if (image != null) R.string.agent_seeing else R.string.agent_thinking
        strip.update(PipMood.THINKING, heading, text(status), pauseButton, clicked = ::pause)
        val request = model.newRequest()
        val connection = channel
        client = request
        val token = generation
        val expected = source
        // Only paper strokes can stream before the full result has been validated.
        val sketch = quick && screen == null && !draft && !teach
        var painting = false
        val stream = if (!sketch) null else InkStream { strokes ->
            main.post {
                if (token != generation || client !== request || !active || !guard()) return@post
                if (!painting) {
                    strip.reveal()
                    strip.update(PipMood.WORKING, heading, text(R.string.agent_painting), pauseButton, clicked = ::pause)
                    painting = true
                }
                val bounds = strip.bounds
                if (!strokes.all { ink.append(it, bounds) }) fail(R.string.agent_canvas_missing)
            }
        }
        service.requests.execute {
            val result = if (token != generation || !valid() || tree.sessionSource() != expected || token != generation) {
                PlannerResult(error = PlannerError.CANCELLED)
            } else {
                val prediction = if (connection != null || service.earlyPlanning) early?.take(turn) else null
                prediction ?: connection?.next(turn, stream?.let { it::feed }) ?: request.next(turn, stream?.let { it::feed })
            }
            main.post {
                if (!active || client !== request || token != generation) return@post
                prepared = null
                client = null
                if (!guard()) return@post
                if (painting && result.action != null && (result.action !is AgentAction.Draw || result.action.canvas != null)) {
                    return@post retry("The streamed drawing changed. Return only the drawing.", R.string.agent_format)
                }
                when {
                    result.error == PlannerError.INVALID_REPLY ->
                        retry("Return just one supported JSON object. For an answer, use one short plain sentence without private values.", R.string.agent_format)
                    result.action == null -> fail(result.problem() ?: R.string.agent_format)
                    else -> consider(result.action)
                }
            }
        }
    }

    private fun pause() {
        if (!active || phase !in setOf(Phase.PLANNING, Phase.PREVIEW)) return
        if (call != null) return LiveCallService.stop()
        service.endVoiceFollowUp()
        routineStep = null
        advance()
        disconnect()
        client?.cancel()
        client = null
        ink.clear()
        service.clearCursor()
        service.watchContent(false)
        phase = Phase.PAUSED
        strip.update(PipMood.PAUSED, heading, text(R.string.agent_paused), R.string.resume) {
            if (phase == Phase.PAUSED && guard()) {
                connect()
                if (observing) service.watchContent(true)
                if (teach) teachNext() else observe()
            }
        }
    }

    private fun advance() {
        generation++
        launchReview = null
        main.removeCallbacks(refresh)
        changeWait?.let(main::removeCallbacks)
        changeWait = null
        refreshing = false
        changedAgain = false
    }

    // A saved step is checked locally. Its errors are not the model's to fix.
    private fun replay(): Boolean {
        if (routineStep != null) {
            routineStep = null
            if (routine.isEmpty()) journal.note("Ran all $routineSize saved routine steps. Check the screen, then finish or continue.")
        }
        val step = routine.firstOrNull() ?: return false
        val origin = source ?: return false
        plannedWithImage = false
        fun perform(action: AgentAction) {
            routineStep = text(R.string.routine_heading, routineSize - routine.size + 1, routineSize)
            consider(action)
        }
        when (step.kind) {
            RoutineKind.OPEN -> withDirectory {
                if (apps.uniqueApp(step.label)?.packageName == step.pkg) perform(AgentAction.Open(step.label)) else handBack()
            }
            RoutineKind.HOME, RoutineKind.BACK -> {
                val key = if (step.kind == RoutineKind.HOME) SystemNavigation.HOME else SystemNavigation.BACK
                if (!sharing || step.kind == RoutineKind.BACK && origin.packageName != step.pkg) handBack()
                else perform(AgentAction.Navigate(key, follow = routine.size > 1))
            }
            RoutineKind.TAP, RoutineKind.SCROLL -> {
                val current = screen
                if (!sharing || tree.isSettings(origin)) handBack()
                else if (current == null && !observing) {
                    observing = true
                    service.watchContent(true)
                    withDirectory { observe() }
                } else current?.routineAction(step, goal)?.takeUnless { service.keyboardVisible() }?.let(::perform) ?: handBack()
            }
        }
        return true
    }

    private fun handBack() {
        journal.note("Saved routine ran ${routineSize - routine.size} of $routineSize steps. " +
            "The next step did not match this screen. Continue the goal from here.")
        routineStep = null
        routine.clear()
        ink.clear()
        phase = Phase.OBSERVING
        strip.update(PipMood.THINKING, heading, text(R.string.agent_thinking))
        afterChange(100) { observe() }
    }

    private fun retry(issue: String, failure: Int = R.string.agent_stuck) {
        if (routineStep != null) return handBack()
        lastIssue = failure
        if (!journal.retry(issue)) return fail(failure)
        if (!observing) service.watchContent(false)
        ink.clear()
        phase = Phase.OBSERVING
        strip.update(PipMood.THINKING, heading, text(R.string.agent_retry))
        afterChange(100) { if (teach) teachNext() else observe() }
    }

    // Pip can use its own overlay and Android shortcuts without inspecting Settings.
    private fun AgentAction.availableFromSettings() = when (this) {
        is AgentAction.Answer, is AgentAction.Launch, is AgentAction.Draft,
        is AgentAction.LocateApp, AgentAction.Apps -> true
        is AgentAction.Draw -> canvas == null
        is AgentAction.Navigate -> when (key) {
            SystemNavigation.HIDE_KEYBOARD -> false
            SystemNavigation.HOME, SystemNavigation.BACK, SystemNavigation.ALL_APPS,
            SystemNavigation.RECENTS, SystemNavigation.NOTIFICATIONS, SystemNavigation.QUICK_SETTINGS -> true
        }
        else -> false
    }

    private fun consider(action: AgentAction) {
        // A private draft never authorizes screen access or another app.
        if (draft && action !is AgentAction.Draft && action !is AgentAction.Answer && action != AgentAction.Blocked) {
            return fail(R.string.agent_manual)
        }
        if (action == AgentAction.Blocked) {
            return fail(when {
                journal.feedback != null -> lastIssue
                observing -> R.string.agent_manual
                else -> R.string.agent_declined
            })
        }
        val search = currentSearch
        if (search != null && (action is AgentAction.Done || action is AgentAction.Answer ||
                action is AgentAction.Launch && action.launchOnly || action is AgentAction.Navigate && !action.follow) &&
            !search.verifiedOn(screen)) {
            val issue = if (search.input == PendingSearch.Input.MISSING) {
                "The app was opened but no search was performed. Use its search field or report blocked."
            } else {
                "No result for the requested search is visible. Check the search controls, wait if loading or report blocked."
            }
            return retry(issue, R.string.agent_unverified)
        }
        val current = screen
        if (teach) {
            if (action.teachRoute() == TeachRoute.REFUSE) {
                return retry("Teach mode: never act. Point at the next control with say, or use say alone.")
            }
            if (action is AgentAction.Point && action.say == null) return retry("Add a short say to the point.")
        } else if (action is AgentAction.Say) {
            return retry("Return just one supported JSON object.", R.string.agent_format)
        }
        if (source?.let(tree::isSettings) == true && !action.availableFromSettings()) {
            return fail(R.string.agent_settings_private)
        }
        when (action) {
            is AgentAction.Answer -> reply(action)
            is AgentAction.Draft -> {
                if (observing || journal.progressed) return fail(R.string.agent_manual)
                journal.step(text(R.string.history_draft))
                present { answer.show(action) }
            }
            AgentAction.Inspect -> {
                if (!sharing) return fail(R.string.agent_needs_screen)
                if (observing) return retry("The current screen is already provided. Use the visible rows.")
                observing = true
                service.watchContent(true)
                withDirectory { observe() }
            }
            AgentAction.Apps -> {
                if (!sharing) return fail(R.string.agent_needs_screen)
                withDirectory { shareApps() }
            }
            is AgentAction.LocateApp -> {
                if (!sharing) return fail(R.string.agent_needs_screen)
                if (!goal.supplies(action.app) && availableApps.none { it.equals(action.app, true) }) {
                    return retry("Use an app named by the user or request available apps.", R.string.agent_missing)
                }
                withDirectory { locateApp(action) }
            }
            is AgentAction.Settings -> launch(action)
            is AgentAction.Launch -> {
                if (action is AgentAction.Open && service.isSettingsName(action.app)) launch(action)
                else withDirectory { launch(action) }
            }
            is AgentAction.Draw -> draw(action)
            is AgentAction.Navigate -> navigate(action)
            else -> {
                if (current == null) return fail(if (sharing) R.string.agent_manual else R.string.agent_needs_screen)
                when (action) {
                    is AgentAction.Done -> finishWithEvidence(action.evidence)
                    AgentAction.Submit -> submitFocusedSearch(current)
                    is AgentAction.Say -> teachSay(action, current)
                    is AgentAction.Swipe, is AgentAction.Drag -> gesture(action, current)
                    AgentAction.Wait -> {
                        if (!journal.begin(current, action)) return fail(R.string.agent_stuck)
                        strip.update(PipMood.THINKING, heading, text(R.string.agent_wait))
                        waitForUpdate(current, elapsedRealtime() + 850)
                    }
                    else -> target(action, current)
                }
            }
        }
    }

    private fun waitForUpdate(current: AgentScreen, until: Long) {
        // Spinner events are frequent. Don't spend a model turn on every frame.
        afterChange((until - elapsedRealtime()).coerceAtLeast(0)) {
            if (elapsedRealtime() >= until) return@afterChange observe()
            val origin = source ?: return@afterChange fail(R.string.agent_focus)
            read({ tree.agentSnapshot(origin, ::valid)?.forAgent(current.app) }) { fresh ->
                if (!guard()) return@read
                if (fresh?.source?.requiresPerson() == true) return@read fail(R.string.agent_challenge)
                if (fresh != null && fresh.source.editorSizes != current.source.editorSizes) {
                    return@read fail(R.string.agent_focus)
                }
                if (fresh != null && fresh.fingerprint() != current.fingerprint()) observe()
                else waitForUpdate(current, until)
            }
        }
    }

    private fun present(continueVoice: Boolean = false, show: () -> Boolean) {
        stop()
        call?.handoff()
        service.clearCursor()
        ink.clear()
        strip.close()
        val shown = show()
        record(if (shown) TaskOutcome.ANSWERED else TaskOutcome.FAILED)
        if (!shown) {
            service.showHandle()
        } else if (!continueVoice || source?.let { service.queueVoiceFollowUp(this, it, keepAnswer = true) } != true) {
            service.endVoiceFollowUp()
        }
    }

    private fun reply(action: AgentAction.Answer) {
        if (output != null) {
            return retry("An answer cannot confirm that action. Verify the requested result.", R.string.agent_unverified)
        }
        val observed = screen
        if (!isValidAnswer(action, observed)) return fail(R.string.agent_manual)
        val origin = source ?: return fail(R.string.agent_focus)
        fun show(placement: AgentScreen?) {
            journal.step(text(R.string.history_answered))
            if (call != null) return finish(action.text, PipMood.DONE)
            present(continueVoice = true) {
                answer.show(action, placement) { next ->
                    ModelSession.current === model && service.agentScreenAccess == consent &&
                        (!vision || service.agentVision) && (!live || service.agentLive) &&
                        service.beginAgent(next, model, origin.windowId, previous = PreviousExchange(goal, action.text))
                }
            }
        }
        if (observed == null) {
            // A follow-up can be answered from context while leaving the photo visible.
            if (guard()) show(feed?.placementFor(origin))
        } else read({ tree.agentSnapshot(origin, ::valid) }) { fresh ->
            if (!guard()) return@read
            if (fresh == null || !observed.source.canRefresh(fresh)) return@read fail(R.string.agent_focus)
            val current = fresh.forAgent(observed.app)
            if (plannedWithImage && observed.source != fresh || !observed.sameRows(current) ||
                currentSearch?.verifiedOn(current) == false) {
                return@read retry("The screen changed. Use the current rows to answer.", R.string.agent_focus)
            }
            if (!isValidAnswer(action, current)) return@read fail(R.string.agent_focus)
            show(current)
        }
    }

    private fun finishWithEvidence(quote: String, keepCursor: Boolean = false, selectedIn: AgentScreen? = null) {
        val current = source ?: return fail(R.string.agent_focus)
        if (!journal.progressed && screen?.canFinishHere(goal, namedApps) != true) {
            return retry("The task has not started. Choose a step that advances the goal.", R.string.agent_unverified)
        }
        val check = output?.outputCheck(quote)
        if (check != null) {
            // A failed private comparison ends the run without feedback to the model.
            read({ tree.agentMatches(current, check, ::valid) }) { matches ->
                if (!guard()) return@read
                if (matches) finish(text(R.string.agent_evidence, quote), PipMood.DONE)
                else fail(R.string.agent_unverified)
            }
            return
        }
        read({ tree.agentSnapshot(current, ::valid)?.forAgent(appName(current.packageName)) }) { fresh ->
            if (!guard()) return@read
            if (fresh?.source?.requiresPerson() == true) return@read fail(R.string.agent_challenge)
            if (selectedIn != null && fresh?.sameNamedSelection(selectedIn, goal, quote) != true) {
                return@read fail(R.string.agent_unverified)
            }
            val result = fresh?.result(goal, quote)?.takeIf {
                screen?.evidence(quote) == true && currentSearch?.verifiedOn(fresh) != false
            }
            if (result.isNullOrBlank()) {
                val issue = if (screen?.evidence(quote) != true) {
                    "The quote cannot confirm completion. Use a different label marked read or selected. Skip tap-only rows."
                } else "The result could not be verified. Check the new screen."
                retry(issue, R.string.agent_unverified)
            } else finish(text(R.string.agent_evidence, result), PipMood.DONE, keepCursor)
        }
    }

    private fun preview(
        action: AgentAction, label: String, decision: Decision, requireSameScreen: Boolean = false,
        step: String = label, move: RoutineStep? = null, run: () -> Unit
    ) {
        if (!guard()) return
        if (teach && action !is AgentAction.Point) return fail(R.string.agent_manual)
        if (routineStep != null && decision != Decision.DIRECT) return handBack()
        if (decision == Decision.MANUAL) return fail(R.string.agent_manual)
        if (decision == Decision.MISSING) return retry("The requested control is unavailable. Choose a different action.")
        val launching = action is AgentAction.Launch
        if (launching || action is AgentAction.Draw || action == AgentAction.Apps || action is AgentAction.LocateApp) {
            strip.reveal()
        }
        val review = decision == Decision.REVIEW || !quick && !teach
        reviewingLaunch = review && action is AgentAction.Open && goal.supplies(action.app)
        val token = generation
        fun proceed() {
            if (!active || token != generation || phase !in setOf(Phase.PREVIEW, Phase.REVIEW)) return
            if (!guard()) return
            val observed = checkedScreen
            advance()
            if (!launching && !journal.begin(screen, action)) return retry("Already tried on this screen. Do something different.")
            if (action !is AgentAction.Tap) output = null
            phase = Phase.ACTING
            journal.step(step, move?.takeIf { decision == Decision.DIRECT })
            if (routineStep != null) routine.removeFirst()
            strip.update(PipMood.WORKING, heading, label, teaching = teach)
            val origin = source
            if ((review || launching) && observed != null && origin != null) {
                read({ tree.agentSnapshot(origin, ::valid) }) { current ->
                    if (!guard()) return@read
                    when {
                        current == null -> fail(R.string.agent_private)
                        current.requiresPerson() -> fail(R.string.agent_challenge)
                        current.editorSizes != observed.editorSizes -> fail(R.string.agent_focus)
                        (review || requireSameScreen) && !observed.matchesReview(current, reviewingLaunch) ->
                            fail(R.string.agent_focus)
                        else -> run()
                    }
                }
            } else if (launching) {
                read(tree::sessionSource) { current ->
                    if (guard() && current == origin) run() else fail(R.string.agent_focus)
                }
            } else run()
        }
        fun show() {
            if (!review) {
                phase = Phase.PREVIEW
                strip.update(PipMood.WORKING, heading, label, pauseButton, teaching = teach, clicked = ::pause)
                return strip.afterPreview(::proceed)
            }
            feed?.follow(null)
            phase = Phase.REVIEW
            strip.update(PipMood.PAUSED, text(R.string.agent_review), label, R.string.agent_allow, approve = true,
                truncated = { fail(R.string.agent_too_long) }) {
                proceed()
            }
            later(APPROVAL_MS) { if (phase == Phase.REVIEW) fail(R.string.preview_expired) }
        }
        // A list can replace a row or close a menu while the model is thinking.
        val page = screen ?: return show()
        val recheck = review || action is AgentAction.Point || action is AgentAction.Navigate || action is AgentAction.Type
        if (launching || !recheck) return show()
        val origin = source ?: return fail(R.string.agent_focus)
        read({ tree.agentSnapshot(origin, ::valid) }) { fresh ->
            if (!guard()) return@read
            when {
                fresh == null -> fail(R.string.agent_private)
                fresh.requiresPerson() -> fail(R.string.agent_challenge)
                page.source.stillMatches(fresh) -> show()
                !page.source.canRefresh(fresh) -> fail(R.string.agent_focus)
                !review && action is AgentAction.Point && !plannedWithImage &&
                    page.item(action.id)?.let { page.beforePoint(fresh, it) } != null -> show()
                else -> refreshPlan()
            }
        }
    }

    private fun refreshPlan() {
        retry("The screen changed. No action was taken. Use the updated IDs for the next action.", R.string.agent_focus)
    }

    private fun shareApps() {
        if (availableApps.isNotEmpty()) return retry("Use the availableApps already supplied.")
        val labels = apps.map { it.label }.filter { apps.uniqueApp(it) != null }.take(200)
        if (labels.isEmpty()) return retry("No launchable apps were found.")
        val label = service.resources.getQuantityString(R.plurals.agent_apps, labels.size, labels.size, model.config.model)
        preview(AgentAction.Apps, label, Decision.REVIEW) {
            read({ tree.sessionSource() == source && service.agentDirectory().entries() == apps }) { unchanged ->
                if (!guard() || !unchanged) return@read fail(R.string.agent_focus)
                availableApps = labels
                if (observing) observe() else plan(null)
            }
        }
    }

    private fun launch(action: AgentAction.Launch) {
        if (action is AgentAction.Open && action.target != null && !goal.supplies(action.target)) {
            return retry("That target was not named. Open the app alone and use its current screen.")
        }
        val continuing = launched != null || currentSearch != null || navigatedInApp
        val browser = action is AgentAction.Search && action.browser
        val searchDecision = (action as? AgentAction.Search)?.request?.agentDecision(goal, continuing, previous?.goal)
        if (action is AgentAction.Search) {
            if (browser && action.request != currentSearch?.web) return fail(R.string.agent_manual)
            if (searchDecision == Decision.MANUAL) return fail(R.string.agent_manual)
        }
        val origin = source ?: return fail(R.string.agent_focus)
        // Only infer a destination directly from an isolated user request.
        val firstRequest = !observing && !live && call == null && previous == null && journal.turns == 1
        val quickHandoff = firstRequest && (sharing || action is AgentAction.Settings)
        read({ service.agentLaunch(goal, action, apps, searchDecision, quickHandoff) }) { launch ->
            if (!guard()) return@read
            if (browser && launch == null) return@read fail(R.string.agent_browser_missing)
            if (launch == null) {
                val issue = when (action) {
                    is AgentAction.AppSearch -> "Native search unavailable. Open the app and use its controls."
                    is AgentAction.DefaultApp -> "Android has no unique default for that purpose. Use a named app or ask for available apps."
                    is AgentAction.Settings -> "This Android page is unavailable on this phone."
                    is AgentAction.Search -> "No verified app could open that public search."
                    is AgentAction.Open -> {
                        val hint = when {
                            observing -> " If the user meant an item on this screen, use its visible row."
                            sharing && !tree.isSettings(origin) -> " Inspect only if the user meant content in the current app."
                            else -> ""
                        }
                        "No unique app matched. For an explicit app request, ask the user to clarify its name.$hint"
                    }
                }
                return@read retry(issue, R.string.agent_missing)
            }
            if (sharing && !observing && !tree.isSettings(origin)) service.watchContent(true)
            if (!launch.systemPage && !action.launchOnly && sharing && !tree.isSettings(origin) && screen == null &&
                (!quick || launch.decision == Decision.REVIEW || changedDestination)) {
                return@read read({ tree.agentObservation(origin, ::valid)?.screen }) checked@{ before ->
                    if (!guard()) return@checked
                    if (before == null) return@checked fail(R.string.agent_private)
                    if (before.requiresPerson()) return@checked fail(R.string.agent_challenge)
                    launchReview = before
                    previewLaunch(action, launch, browser)
                }
            }
            previewLaunch(action, launch, browser)
        }
    }

    private fun previewLaunch(action: AgentAction.Launch, launch: AgentLaunch, browser: Boolean) {
        val label = when (action) {
            is AgentAction.Search -> text(if (browser) R.string.agent_browser_retry else R.string.agent_search,
                launch.label, action.request.query)
            is AgentAction.AppSearch -> if (launch.nativeSearch) text(R.string.agent_search, launch.label, action.query)
                else text(R.string.agent_open, launch.label)
            else -> text(R.string.agent_open, launch.label)
        }
        val decision = if (changedDestination && launch.decision == Decision.DIRECT) Decision.REVIEW else launch.decision
        val step = if (action is AgentAction.Search || action is AgentAction.AppSearch && launch.nativeSearch) {
            text(R.string.history_searched, launch.label)
        } else label
        val move = if (action is AgentAction.Open && !launch.systemPage) {
            RoutineStep(RoutineKind.OPEN, launch.label, launch.packageName)
        } else null
        preview(action, label, decision, requireSameScreen = browser, step = step, move = move) {
            read({ launch.checkedIntent(service) }) dispatch@{ intent ->
                if (!guard()) return@dispatch
                if (intent == null) {
                    // A default or installed app changed. Discard its approval before replanning.
                    apps = emptyList()
                    namedApps = emptyList()
                    availableApps = emptyList()
                    changedDestination = true
                    return@dispatch retry("The destination changed before launch. Select it again.", R.string.agent_missing)
                }
                if (!journal.begin(screen, action)) return@dispatch retry("This app was already opened. Try another action.")
                changedDestination = false
                phase = Phase.CHECKING
                feed?.follow(null)
                try {
                    service.startActivity(intent)
                } catch (_: RuntimeException) {
                    return@dispatch fail(R.string.agent_missing)
                }
                if (launch.systemPage) {
                    source = null
                    return@dispatch finish(text(R.string.agent_system_handoff, launch.label), PipMood.PAUSED)
                }
                val pending = PendingLaunch(launch, action, elapsedRealtime())
                if (sharing && action is AgentAction.Search) {
                    strip.update(PipMood.THINKING, heading, text(R.string.agent_wait))
                }
                afterChange(100) { awaitLaunch(pending) }
            }
        }
    }

    private class PendingLaunch(val launch: AgentLaunch, val action: AgentAction.Launch, val since: Long) {
        var search = when (action) {
            is AgentAction.Search -> PendingSearch(launch.packageName, action.request.query, action.request,
                resultsOnly = action.resultsOnly)
            is AgentAction.AppSearch -> PendingSearch(launch.packageName, action.query,
                input = if (launch.nativeSearch) PendingSearch.Input.INTENT else PendingSearch.Input.MISSING,
                resultsOnly = action.resultsOnly)
            else -> null
        }
        var firstWindowAt: Long? = null
        private var hiddenWindow: Int? = null
        private var hiddenSince = 0L

        // A cold start can have a window before Android exposes its first view.
        fun needsUser(window: ControlTree.LaunchWindow): Boolean {
            val id = window.inaccessible
            if (hiddenWindow != id) {
                hiddenWindow = id
                hiddenSince = elapsedRealtime()
            }
            val limit = if (firstWindowAt == null && window.waitingForRoot) SETTLE_MS else 1000L
            return id != null && elapsedRealtime() - hiddenSince >= limit
        }
    }

    // A splash screen can be replaced by another window of the same app.
    private fun awaitLaunch(pending: PendingLaunch, candidate: SelectionSource? = null, previous: ControlScreen? = null) {
        if (!valid() || !strip.visible) return fail(R.string.agent_focus)
        if (elapsedRealtime() - pending.since >= LAUNCH_MS) return fail(R.string.agent_unverified)
        read(tree::launchWindow) { window ->
            if (!valid() || !strip.visible) return@read fail(R.string.agent_focus)
            if (pending.needsUser(window)) return@read finish(text(R.string.agent_protected_handoff), PipMood.PAUSED)
            val current = window.destination
            if (current == null || current == source && pending.firstWindowAt == null &&
                current.packageName != pending.launch.packageName) {
                return@read afterChange(100) { awaitLaunch(pending) }
            }
            if (current.packageName != pending.launch.packageName) return@read fail(R.string.agent_handoff)
            if (pending.firstWindowAt == null) pending.firstWindowAt = elapsedRealtime()
            val handoff = !sharing || pending.action.launchOnly
            if (current != candidate) {
                // A launch-only request checks the window across the transition without reading its contents.
                val delay = if (handoff) service.resources.getInteger(android.R.integer.config_mediumAnimTime).toLong() else 65L
                return@read later(delay) { awaitLaunch(pending, current) }
            }
            if (handoff) {
                source = current
                if (sharing) finish(text(R.string.agent_evidence, pending.launch.label), PipMood.DONE)
                else finish(text(R.string.agent_opened, pending.launch.label), PipMood.PAUSED, verifiedLaunch = true)
                return@read
            }
            checkArrival(pending, current, previous)
        }
    }

    private fun checkArrival(pending: PendingLaunch, current: SelectionSource, previous: ControlScreen?) {
        val launch = pending.launch
        val action = pending.action
        val search = pending.search?.takeUnless { it.input == PendingSearch.Input.MISSING }
        val opening = action as? AgentAction.Open
        read({
            val name = launch.app?.label ?: service.appLabel(current.packageName)
            tree.agentObservation(current, ::valid)?.screen?.forAgent(name)
        }) { fresh ->
            if (!valid() || !strip.visible) return@read fail(R.string.agent_focus)
            if (tree.activeWindowId() != current.windowId) return@read awaitLaunch(pending)
            val elapsed = elapsedRealtime() - (pending.firstWindowAt ?: pending.since)
            if (fresh == null) {
                if (elapsed >= if (search == null) 1200L else SEARCH_LOAD_MS) return@read fail(R.string.agent_private)
                return@read afterChange(160) { awaitLaunch(pending, current) }
            }
            if (fresh.source.requiresPerson()) return@read fail(R.string.agent_challenge)
            // Android can report the whole window at its mid-animation offset.
            if (elapsed < 750) {
                val display = manager.maximumWindowMetrics.bounds
                val outside = fresh.items.any { row ->
                    val target = row.target
                    target.actionable && !display.contains(target.left, target.top, target.right, target.bottom)
                }
                if (outside) return@read later(65) { awaitLaunch(pending, current) }
            }
            if (search != null && elapsed < SEARCH_LOAD_MS) {
                pending.search = search.observe(fresh)
                if (!search.verifiedOn(fresh)) {
                    return@read afterChange(240) { awaitLaunch(pending, current, fresh.source) }
                }
                if (search.resultsOnly) return@read acceptLaunch(pending, current, fresh)
            }
            val budget = if (search == null) SETTLE_MS else SEARCH_LOAD_MS
            if (elapsed < budget && fresh.source != previous) {
                return@read later(if (search == null) 85 else 140) { awaitLaunch(pending, current, fresh.source) }
            }
            if (search == null && elapsed < 750 && fresh.hasLoadingTabs(opening?.target)) {
                return@read afterChange(120) { awaitLaunch(pending, current, fresh.source) }
            }
            acceptLaunch(pending, current, fresh)
        }
    }

    private fun acceptLaunch(pending: PendingLaunch, current: SelectionSource, fresh: AgentScreen) {
        val launch = pending.launch
        val action = pending.action
        source = current
        launched = launch.app
        navigatedInApp = false
        currentSearch = pending.search ?: currentSearch?.takeUnless { it.verifiedOn(screen) }
        observing = true
        service.watchContent(true)
        val summary = when (action) {
            is AgentAction.Search -> "search ${action.request.site} for ${action.request.query}"
            is AgentAction.AppSearch -> if (launch.nativeSearch) "search ${launch.label} for ${action.query}"
                else "opened ${launch.label} without submitting a query, use the app's search controls"
            else -> "open ${launch.label}"
        }
        journal.observed(summary, "opened ${launch.label}")
        screen = fresh
        phase = Phase.OBSERVING
        if (action is AgentAction.Open && action.target != null && quick) {
            val step = fresh.namedTarget(goal, action.target, action.pointOnly)
            if (step != null) {
                if (!journal.nextTurn()) return fail(R.string.agent_limit)
                feed?.follow(current.windowId)
                if (step is AgentAction.Tap && fresh.item(step.id)?.target?.selected == true) {
                    return finishWithEvidence(action.target, selectedIn = fresh)
                }
                return target(step, fresh, fromLaunch = true)
            }
        }
        ready(current, fresh)
    }

    private fun finishSearch(observed: AgentScreen): Boolean {
        val search = currentSearch ?: return false
        if (!search.resultsOnly || !search.verifiedOn(observed)) return false
        val window = source ?: return false
        phase = Phase.CHECKING
        read({ tree.agentSnapshot(window, ::valid) }) { fresh ->
            if (!guard()) return@read
            if (fresh == null || !observed.source.canRefresh(fresh)) return@read fail(R.string.agent_focus)
            if (search.verifiedOn(fresh.forAgent(observed.app))) {
                finish(text(R.string.agent_results, search.query), PipMood.DONE)
            } else retry("The search changed. Verify the current results.", R.string.agent_unverified)
        }
        return true
    }

    private fun locateApp(action: AgentAction.LocateApp) {
        val app = apps.uniqueApp(action.app) ?: return retry("No unique launchable app matched.", R.string.agent_missing)
        val origin = source ?: return fail(R.string.agent_focus)
        val decision = if (call != null || !goal.supplies(app.label)) Decision.REVIEW else Decision.DIRECT
        service.watchContent(true)
        preview(action, text(R.string.agent_locate, app.label), decision) {
            read({
                service.homePackage()?.takeIf {
                    controlApp(it, service.packageName) && service.agentDirectory().entries().uniqueApp(app.label) == app &&
                        tree.sessionSource() == origin
                }
            }) { launcher ->
                if (!guard()) return@read
                if (launcher == null) return@read fail(R.string.agent_focus)
                feed?.follow(null)
                screen = null
                observing = false
                phase = Phase.CHECKING
                val finder = IconFinder(app, launcher)
                if (service.performGlobalAction(SystemNavigation.HOME.action)) later(90) { finder.scan() }
                else fail(R.string.agent_unverified)
            }
        }
    }

    // This action ends on the phone. No drawer rows or screenshots enter a new model turn.
    private inner class IconFinder(val app: LaunchableApp, val launcher: String) {
        private val until = elapsedRealtime() + LAUNCH_MS
        private val pages = mutableSetOf<List<String>>()
        private val labels = apps.mapTo(mutableSetOf()) { it.label }
        private var home: ControlScreen? = null
        private var arrived = false

        private fun missing() = finish(text(R.string.agent_icon_missing, app.label), PipMood.PAUSED)

        fun scan(previous: ControlScreen? = null) {
            if (!valid() || !strip.visible) return fail(R.string.agent_focus)
            if (elapsedRealtime() >= until) return missing()
            read({
                val window = tree.sessionSource()
                val view = if (window?.packageName == launcher) tree.agentSnapshot(window, ::valid) else null
                window to view
            }) { (window, view) ->
                if (!valid() || !strip.visible) return@read fail(R.string.agent_focus)
                if (window == null || window.packageName != launcher) {
                    if (arrived || window != null && window != source) return@read fail(R.string.agent_focus)
                    return@read afterChange(110) { scan() }
                }
                if (arrived && window != source) return@read fail(R.string.agent_focus)
                source = window
                arrived = true
                phase = Phase.ACTING
                if (!guard()) return@read
                if (view == null || view != previous) return@read later(90) { scan(view) }
                if (view.requiresPerson() || view.editorSizes.any { it > 0 }) return@read fail(R.string.agent_challenge)
                if (home == null) {
                    // From another app some launchers show a system taskbar instead of the drawer.
                    home = view
                    arrived = false
                    phase = Phase.CHECKING
                    if (!service.performGlobalAction(SystemNavigation.ALL_APPS.action)) return@read missing()
                    return@read later(service.resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()) { scan() }
                }
                if (view == home) return@read missing()
                val icon = view.launcherIcon(app.label, labels)
                if (icon != null && service.area.contains(icon.left, icon.top, icon.right, icon.bottom)) {
                    return@read point(window, icon)
                }
                if (icon == null && view.targets.any { it.clickable && it.label.equals(app.label, true) }) return@read missing()
                val list = view.launcherList(labels) ?: return@read missing()
                val page = view.targets.filter { it.clickable }.map { it.label }
                if (pages.size >= 12 || !pages.add(page)) return@read missing()
                val down = ControlStep.Scroll(ScrollDirection.DOWN)
                read({ tree.agentPerform(window, list, down, view, ::valid) }) page@{ result ->
                    if (!guard()) return@page
                    if (result != AgentDispatch.Sent) return@page missing()
                    later(180) { scan() }
                }
            }
        }

        private fun point(window: SelectionSource, icon: ControlTarget) {
            if (service.keyboardVisible()) return missing()
            strip.reveal(icon)
            service.pointAtIcon(icon) {
                if (!guard()) return@pointAtIcon
                read({
                    service.homePackage() == launcher && service.agentDirectory().entries().uniqueApp(app.label) == app &&
                        tree.agentSnapshot(window, ::valid)?.launcherIcon(app.label, labels) == icon
                }) { confirmed ->
                    if (!guard()) return@read
                    if (!confirmed || service.keyboardVisible()) return@read fail(R.string.agent_focus)
                    finish(text(R.string.agent_point, app.label), PipMood.DONE, keepCursor = true)
                }
            }
        }
    }

    private fun navigate(action: AgentAction.Navigate) {
        if (!sharing) return fail(R.string.agent_needs_screen)
        val origin = source ?: return fail(R.string.agent_focus)
        if (action.key == SystemNavigation.BACK && screen == null && !tree.isSettings(origin)) {
            // Check for unsaved text locally before previewing Back.
            return read({ tree.agentSnapshot(origin, ::valid) }) { before ->
                if (guard()) navigateFrom(action, origin, before)
            }
        }
        navigateFrom(action, origin, screen?.source)
    }

    private fun navigateFrom(action: AgentAction.Navigate, origin: SelectionSource, before: ControlScreen?) {
        val key = action.key
        val back = key == SystemNavigation.BACK
        val hide = key == SystemNavigation.HIDE_KEYBOARD
        val panel = !back && !hide && key != SystemNavigation.HOME
        val ime = (back || hide) && service.keyboardVisible(onFailure = false)
        if (hide && !ime) return retry("The keyboard is not visible. Do not navigate away.", R.string.agent_unverified)
        val review = when {
            panel && (call != null || live) -> true
            back && before == null -> true
            back && !ime && before?.editorSizes?.any { it > 0 } == true -> true
            else -> false
        }
        val label = text(key.label)
        val move = when (key) {
            SystemNavigation.HOME -> RoutineStep(RoutineKind.HOME)
            SystemNavigation.BACK -> RoutineStep(RoutineKind.BACK, pkg = origin.packageName)
            else -> null
        }
        preview(action, label, if (review) Decision.REVIEW else Decision.DIRECT, move = move) {
            read({
                val launcher = if (key == SystemNavigation.HOME) service.homePackage() else null
                val baseline = if (before != null) tree.agentSnapshot(origin, ::valid) else null
                val same = tree.sessionSource() == origin && (before == null || before.stillMatches(baseline))
                Triple(launcher, baseline, same)
            }) { (launcher, baseline, same) ->
                if (!guard() || !same) return@read fail(R.string.agent_focus)
                if ((back || hide) && ime != service.keyboardVisible(onFailure = !ime)) return@read fail(R.string.agent_focus)
                phase = Phase.CHECKING
                feed?.follow(null)
                if (!service.performGlobalAction(key.action)) return@read fail(R.string.agent_unverified)
                if (panel) {
                    return@read finish(text(R.string.agent_panel_handoff), PipMood.PAUSED)
                }
                // An app may block its accessibility read while finishing.
                val timeout = Runnable { fail(R.string.agent_unverified) }
                main.postDelayed(timeout, SETTLE_MS)
                fun check(candidate: SelectionSource? = null): Unit = read(tree::sessionSource) settled@{ now ->
                    if (!valid() || !strip.visible) return@settled fail(R.string.agent_focus)
                    val home = key == SystemNavigation.HOME
                    val changed = now != origin || ime && !service.keyboardVisible()
                    if (hide && now != null && now != origin) return@settled fail(R.string.agent_focus)
                    if (now == null || candidate != now || home && now.packageName != launcher)
                        return@settled later(80) { check(now) }
                    if (tree.activeWindowId() != now.windowId) return@settled later(80) { check() }
                    fun arrived() {
                        main.removeCallbacks(timeout)
                        source = now
                        if (!action.follow) {
                            val status = when {
                                home -> R.string.agent_at_home
                                hide -> R.string.agent_keyboard_hidden
                                else -> R.string.agent_went_back
                            }
                            return finish(text(status), PipMood.DONE)
                        }
                        if (currentSearch?.verifiedOn(screen) == true) currentSearch = null
                        launched = null
                        navigatedInApp = false
                        screen = null
                        journal.observed(label, "navigation verified")
                        // Back can reveal an unrelated app. Continue from the goal before sharing new rows.
                        observing = !tree.isSettings(now) && (home || now.packageName == origin.packageName)
                        service.watchContent(observing)
                        observe()
                    }
                    if (home || changed) return@settled arrived()
                    if (hide) return@settled later(80) { check(now) }
                    // Back can replace an app fragment without replacing its Android window.
                    read({ tree.agentSnapshot(now, ::valid) }) verified@{ after ->
                        if (!valid() || !strip.visible) return@verified fail(R.string.agent_focus)
                        // Back can also finish the activity while its old fragment is being read.
                        if (tree.activeWindowId() != now.windowId) return@verified check()
                        if (baseline != null && after != null && !after.requiresPerson() &&
                            baseline.forAgent("").fingerprint() != after.forAgent("").fingerprint()) {
                            return@verified arrived()
                        }
                        later(95) { check(now) }
                    }
                }
                afterChange(90) { check() }
            }
        }
    }

    private fun gesture(action: AgentAction, current: AgentScreen) {
        val origin = source ?: return fail(R.string.agent_focus)
        val observed = current.source
        val area = (action as? AgentAction.Swipe)?.id?.let {
            current.item(it) ?: return retry("The requested area is not visible. Use the current IDs.")
        }
        val from = (action as? AgentAction.Drag)?.let { current.item(it.from)?.target }
        val to = (action as? AgentAction.Drag)?.let { current.item(it.to)?.target }
        val label = when {
            action is AgentAction.Swipe && observed.canAgentSwipe(area?.target) && !service.keyboardVisible() ->
                text(when (action.direction) {
                    ScrollDirection.UP -> R.string.agent_swipe_up
                    ScrollDirection.DOWN -> R.string.agent_swipe_down
                    ScrollDirection.LEFT -> R.string.agent_swipe_left
                    ScrollDirection.RIGHT -> R.string.agent_swipe_right
                }).let { if (area == null) it else text(R.string.agent_swipe_area, it, area.label) }
            from != null && to != null && observed.canAgentDrag(from, to) -> text(R.string.step_drag, from.label, to.label)
            else -> return retry("Gesture unavailable. Check for a keyboard, draggable source and visible destination.")
        }
        strip.reveal(area?.target ?: from)
        preview(action, label, Decision.REVIEW) {
            val token = generation
            phase = Phase.CHECKING
            pendingClick = true
            fun running() = generation == token && valid()
            fun complete(sent: Boolean) {
                if (!active || generation != token) return
                pendingClick = false
                if (sent) outcome(current, label, tapped = true) else fail(R.string.agent_focus)
            }
            if (action is AgentAction.Swipe) {
                service.agentSwipe(origin, observed, action.direction, { strip.bounds }, ::running, ::complete, target = area?.target)
            } else {
                service.agentDrag(origin, observed, checkNotNull(from), checkNotNull(to), { strip.bounds }, ::running, ::complete)
            }
        }
    }

    private fun target(action: AgentAction, current: AgentScreen, fromLaunch: Boolean = false) {
        val item = when (action) {
            is AgentAction.Tap -> current.item(action.id)
            is AgentAction.Hold -> current.item(action.id)
            is AgentAction.Type -> current.item(action.id)
            is AgentAction.Point -> current.item(action.id)
            is AgentAction.Scroll -> action.id?.let(current::item) ?: if (action.id != null) null
                else current.items.singleOrNull { action.direction in it.target.scrollActions }
            else -> null
        } ?: return retry("That ID is not available on the current screen. Read the current row IDs.")
        if (teach && !teachCanPoint(item.label)) return fail(R.string.agent_manual)
        val step: ControlStep
        val label: String
        val decision: Decision
        when (action) {
            is AgentAction.Tap -> {
                step = ControlStep.Tap(item.label)
                label = text(R.string.agent_tap, item.label)
                decision = item.tapDecision(goal, screen = current.source)
            }
            is AgentAction.Hold -> {
                step = ControlStep.Tap(item.label, hold = true)
                label = text(R.string.step_hold, item.label)
                decision = item.tapDecision(goal, hold = true)
            }
            is AgentAction.Type -> {
                step = ControlStep.Type(item.label, action.text)
                label = text(if (action.submit) R.string.agent_type_search else R.string.agent_type,
                    action.text, item.label)
                decision = item.entryDecision(goal, action.text, current.app,
                    current.source.packageName == startingApp, action.submit, namedApps)
            }
            is AgentAction.Scroll -> {
                step = ControlStep.Scroll(action.direction)
                label = text(R.string.agent_scroll, action.direction.name.lowercase())
                decision = if (action.direction in item.target.scrollActions) Decision.DIRECT else Decision.MISSING
            }
            is AgentAction.Point -> {
                step = ControlStep.Point(item.label)
                label = action.say?.takeIf { teach }?.let { text(R.string.teach_step, steps + 1, it) }
                    ?: text(R.string.agent_point, item.label)
                decision = Decision.DIRECT
            }
            else -> return fail(R.string.agent_format)
        }
        if (action !is AgentAction.Scroll && decision != Decision.MANUAL) strip.reveal(item.target)
        val entered = when {
            action is AgentAction.Type -> text(R.string.history_entered)
            // A lesson can mention what to type. Keep only the control's name.
            teach -> text(R.string.agent_point, item.label)
            else -> label
        }
        val move = when (action) {
            is AgentAction.Tap -> RoutineStep(RoutineKind.TAP, item.label, current.source.packageName)
            is AgentAction.Scroll -> RoutineStep(RoutineKind.SCROLL, action.direction.name, current.source.packageName)
            else -> null
        }
        preview(action, label, decision, step = entered, move = move) {
            val origin = source ?: return@preview fail(R.string.agent_focus)
            read({ tree.agentSnapshot(origin, ::valid) }) { fresh ->
                if (!guard()) return@read
                val directTap = quick && decision == Decision.DIRECT && action is AgentAction.Tap
                // A named launch targets a label before any image of this app is used.
                val byLabel = !plannedWithImage || fromLaunch
                val directPoint = quick && byLabel && action is AgentAction.Point
                val verified = when {
                    current.source.stillMatches(fresh) -> current
                    directPoint -> current.beforePoint(fresh, item)
                    directTap && byLabel -> current.afterLayout(fresh, item)
                    else -> null
                }
                fun changed(before: AgentScreen, after: ControlScreen?, target: ControlTarget) {
                    if (teach || (directTap || directPoint) && before.canReplan(after, target)) {
                        service.clearCursor()
                        refreshPlan()
                    } else fail(R.string.agent_focus)
                }
                val followTab = directTap && byLabel && item.target.node.navigationRole()
                fun flyTo(view: AgentScreen, row: AgentItem, follow: Boolean) {
                    val target = row.target
                    // Android reports Changed before dispatch. Only follow a bounds-only move once.
                    fun shifted(after: ControlScreen?) {
                        val moved = if (follow) view.afterLayout(after, row) else null
                        val next = moved?.item(row.id)
                        if (moved == null || next == null || next.target == target) return changed(view, after, target)
                        phase = Phase.ACTING
                        strip.reveal(next.target)
                        flyTo(moved, next, false)
                    }
                    service.fly(target, step) {
                        if (!guard()) return@fly
                        if (step is ControlStep.Point) {
                            read({ tree.agentSnapshot(origin, ::valid) }) check@{ pointed ->
                                if (!guard()) return@check
                                if (!view.source.stillMatches(pointed) && !(directPoint && view.stableTarget(pointed, target))) {
                                    return@check shifted(pointed)
                                }
                                if (teach) return@check awaitUser(view, label,
                                    "Step ${steps + 1}: pointed at ${row.label}, said \"${(action as AgentAction.Point).say}\"")
                                finish(label, PipMood.DONE, keepCursor = true)
                            }
                            return@fly
                        }
                        pendingClick = true
                        phase = Phase.CHECKING
                        feed?.follow(null)
                        read({ tree.agentPerform(origin, target, step, view.source, ::valid) }) performed@{ result ->
                            if (result != AgentDispatch.Sent) {
                                pendingClick = false
                                if (result is AgentDispatch.Changed && guard()) return@performed shifted(result.screen)
                                return@performed fail(R.string.agent_focus)
                            }
                            val entry = if (step is ControlStep.Type) VerifiedEntry(target, step.text) else null
                            val finalTab = action is AgentAction.Tap && action.finishOnSelection &&
                                decision == Decision.DIRECT
                            outcome(view, label, entry, tapped = step is ControlStep.Tap,
                                selection = target.takeIf { finalTab }, submit = action is AgentAction.Type && action.submit)
                        }
                    }
                }
                if (verified == null) {
                    if (followTab && fresh != null && current.awaitingTabLayout(fresh, item)) {
                        return@read later(85) {
                            if (!guard()) return@later
                            read({ tree.agentSnapshot(origin, ::valid) }) check@{ settled ->
                                if (!guard()) return@check
                                val ready = current.afterLayout(settled, item) ?: return@check fail(R.string.agent_focus)
                                val row = ready.item(item.id) ?: return@check fail(R.string.agent_focus)
                                strip.reveal(row.target)
                                flyTo(ready, row, false)
                            }
                        }
                    }
                    return@read changed(current, fresh, item.target)
                }
                val verifiedItem = verified.item(item.id) ?: return@read fail(R.string.agent_focus)
                if (verified !== current) strip.reveal(verifiedItem.target)
                flyTo(verified, verifiedItem, directPoint || followTab)
            }
        }
    }

    private fun submitFocusedSearch(current: AgentScreen) {
        if (current.source.searchField == null) return retry("No focused Search key. Use a visible control if available.")
        val origin = source ?: return fail(R.string.agent_focus)
        val label = text(R.string.agent_submit)
        preview(AgentAction.Submit, label, Decision.REVIEW) {
            phase = Phase.CHECKING
            read({ tree.agentSubmitFocusedSearch(origin, current.source, ::valid) }) { sent ->
                if (!sent) return@read fail(R.string.agent_focus)
                outcome(current, label)
            }
        }
    }

    private fun outcome(
        before: AgentScreen, summary: String, entry: VerifiedEntry? = null,
        tapped: Boolean = false, selection: ControlTarget? = null, submit: Boolean = false
    ) {
        val since = elapsedRealtime()
        val old = before.items.map { it.label to it.flags() }.toSet()
        val wasEditing = before.source.targets.any { it.editorFocused }
        var candidate: ControlScreen? = null
        fun check(): Unit = read(tree::selectionSource) settled@{ now ->
            pendingClick = false
            val remaining = elapsedRealtime() - since < SETTLE_MS
            if (now == null && remaining) return@settled afterChange(95, ::check)
            if (now == null || now.packageName != before.source.packageName) return@settled fail(R.string.agent_handoff)
            if ((entry != null || candidate != null) && now != source) return@settled fail(R.string.agent_focus)
            source = now
            read({
                if (entry != null && !tree.agentMatches(now, entry, ::valid)) null
                else tree.agentSnapshot(now, ::valid)?.forAgent(before.app)
            }) { after ->
                if (after?.source?.requiresPerson() == true) return@read fail(R.string.agent_challenge)
                val focusChanged = after != null && wasEditing != after.source.targets.any { it.editorFocused }
                if (after == null || !focusChanged && entry == null && after.fingerprint() == before.fingerprint()) {
                    if (remaining) return@read afterChange(120, ::check)
                    if (entry != null || after == null) return@read fail(R.string.agent_unverified)
                    journal.accepted(summary)
                    return@read retry("Android accepted $summary. No labels changed. Filled fields are hidden. Do not repeat it.")
                }
                if (!guard()) return@read
                val search = currentSearch
                if (entry != null && search != null && search.packageName == now.packageName &&
                    search.query.equals(entry.text, true) && entry.target.isSearchControl()) {
                    currentSearch = search.copy(input = PendingSearch.Input.TYPED)
                }
                if (submit && entry != null) {
                    if (after.source.searchField == null && elapsedRealtime() - since < 450) {
                        return@read afterChange(55, ::check)
                    }
                    return@read read({ tree.agentSubmitSearch(now, entry, ::valid) }) submitted@{ sent ->
                        if (sent) return@submitted outcome(after, summary)
                        if (!guard()) return@submitted
                        read({ tree.agentMatches(now, entry, ::valid) }) verified@{ unchanged ->
                            if (!unchanged) return@verified fail(R.string.agent_focus)
                            journal.observed("Typed into the field", "text verified")
                            retry("Text entered. No Search key was available. Check visible results or a search button. Do not type it again.")
                        }
                    }
                }
                val changed = after.items.filter { it.label to it.flags() !in old }
                    .take(3).joinToString(", ") { it.label }
                // A menu can lose rows before the destination appears. The IME can resize the whole page.
                if (entry == null && selection == null && (tapped || wasEditing || focusChanged) &&
                    elapsedRealtime() - since < 450 && (candidate != after.source || changed.isBlank() && !focusChanged)) {
                    phase = Phase.OBSERVING
                    val keyboardTransition = candidate == null && focusChanged
                    candidate = after.source
                    return@read later(if (keyboardTransition) 225 else 75, ::check)
                }
                if (tapped) {
                    navigatedInApp = true
                    // A setup page can change without showing results.
                    if (currentSearch?.verifiedOn(before) == true) currentSearch = null
                    output = after.newOutput(before, output)
                }
                journal.observed(summary, when {
                    entry != null -> "text verified"
                    output != null -> "a new private result is ready to check"
                    else -> changed.ifBlank { "screen changed" }
                })
                phase = Phase.OBSERVING
                feed?.follow(now.windowId)
                if (selection != null && output == null && currentSearch == null &&
                    after.confirmsSelection(before, selection, goal)) {
                    screen = after
                    return@read finishWithEvidence(selection.label, keepCursor = true)
                }
                if (finishSearch(after)) return@read
                // The post-action snapshot is already fresh. Plan while the animation settles.
                if (vision || after.items.isEmpty()) observe()
                else {
                    screen = after
                    plan(null)
                }
            }
        }
        afterChange(85, ::check)
    }

    private fun draw(action: AgentAction.Draw) {
        if (action.canvas != null && !observing) return fail(R.string.agent_needs_screen)
        val canvas = action.canvas?.let { screen?.item(it)?.takeIf(AgentItem::canvas) }
        if (action.canvas != null && canvas == null) return fail(R.string.agent_canvas_missing)
        val count = action.drawing.strokeCount
        if (canvas != null && screen?.source?.clearCanvas(canvas.target) != true) return fail(R.string.agent_canvas_missing)
        val label = if (canvas != null) service.resources.getQuantityString(R.plurals.agent_canvas, count, count, canvas.label)
            else service.resources.getQuantityString(R.plurals.agent_sketch, count, count)
        preview(action, label, if (canvas == null) Decision.DIRECT else Decision.REVIEW) {
            if (!guard()) return@preview
            val current = source ?: return@preview fail(R.string.agent_focus)
            val shown = if (canvas == null) {
                ink.show(action.drawing, strip.bounds) {
                    if (guard()) offerDrawing(action.drawing)
                }
            } else {
                val target = canvas.target
                val area = Rect(target.left, target.top, target.right, target.bottom)
                val approved = screen?.source ?: return@preview fail(R.string.agent_focus)
                val token = generation
                ink.write(action.drawing, area, strip.bounds, {
                    approved.stillMatches(tree.agentSnapshot(current) { generation == token && valid() })
                }) { ok ->
                    if (ok && focused()) finish(text(R.string.agent_ink_sent), PipMood.PAUSED)
                    else fail(R.string.agent_unverified)
                }
            }
            if (!shown) fail(R.string.agent_canvas_missing)
        }
    }

    private fun offerDrawing(drawing: InkDrawing) {
        stop()
        record(TaskOutcome.DONE)
        service.endVoiceFollowUp()
        service.clearCursor()
        val token = generation
        val message = service.resources.getQuantityString(R.plurals.agent_drew, drawing.strokeCount, drawing.strokeCount)
        val title = text(if (call == null) R.string.agent_done else R.string.call_title)
        fun dismiss() {
            if (generation == token) call?.dismissDrawing() ?: service.showHandle()
        }
        call?.keepDrawing(message)
        strip.update(PipMood.DONE, title, message,
            R.string.agent_save, finished = call == null) {
            if (generation != token) return@update
            main.removeCallbacksAndMessages(null)
            strip.update(PipMood.WORKING, title, text(R.string.agent_saving), finished = call == null)
            service.reads.execute {
                val saved = service.saveDrawing(drawing)
                main.post {
                    if (generation != token) return@post
                    val mood = if (saved) PipMood.DONE else PipMood.ERROR
                    val status = if (saved) R.string.agent_saved else R.string.agent_save_error
                    strip.update(mood, title, text(status), R.string.close, finished = call == null) { dismiss() }
                    main.postDelayed({ dismiss() }, 8000)
                }
            }
        }
        main.postDelayed({ dismiss() }, 90_000)
    }

    private fun teachSay(action: AgentAction.Say, current: AgentScreen) {
        val origin = source ?: return fail(R.string.agent_focus)
        if (!journal.begin(current, action)) return retry("Already said on this screen. Wait for the user or choose another step.")
        service.clearCursor()
        read({ tree.agentSnapshot(origin, ::valid) }) { fresh ->
            if (!guard()) return@read
            if (!current.source.stillMatches(fresh)) return@read retry("The screen changed. Teach from the updated IDs.")
            awaitUser(current, text(R.string.teach_step, steps + 1, action.text), "Step ${steps + 1}: said \"${action.text}\"")
        }
    }

    private fun awaitUser(shown: AgentScreen, line: String, summary: String) {
        if (!guard()) return
        advance()
        steps++
        lesson = shown
        lessonStep = summary
        phase = Phase.WAITING
        main.removeCallbacks(limit)
        waitingSince = elapsedRealtime()
        strip.update(PipMood.PAUSED, text(R.string.teach_heading), line, R.string.teach_skip, teaching = true) {
            if (phase == Phase.WAITING) learned("skipped by the user")
        }
        later(TEACH_WAIT_MS) {
            if (phase == Phase.WAITING) finish(text(R.string.teach_still_here), PipMood.PAUSED, state = R.string.teach_heading)
        }
        if (touchedAt >= plannedAt) userActed(TEACH_SETTLE_MS)
    }

    // Wait for the screen to settle after the user acts. Ticking content alone is not a step.
    private fun userActed(delay: Long) {
        if (phase != Phase.WAITING) return
        val shown = lesson ?: return
        afterChange(delay) {
            val origin = source ?: return@afterChange fail(R.string.agent_focus)
            read({
                val now = tree.sessionSource()
                now to if (now == origin) tree.agentSnapshot(now, ::valid)?.forAgent(shown.app) else null
            }) { (now, fresh) ->
                if (phase != Phase.WAITING || now == null) return@read
                if (now == origin && (fresh == null || fresh.fingerprint() == shown.fingerprint())) return@read
                learned("the user changed the screen")
            }
        }
    }

    private fun learned(result: String) {
        waited += elapsedRealtime() - waitingSince
        waitingSince = 0L
        advance()
        main.removeCallbacks(limit)
        main.postDelayed(limit, (MAX_RUN_MS - runTime()).coerceAtLeast(0))
        journal.observed(lessonStep, result)
        lesson = null
        teachNext()
    }

    private fun relearn() {
        advance()
        client?.cancel()
        client = null
        phase = Phase.OBSERVING
        service.clearCursor()
        later(TEACH_SETTLE_MS) { teachNext() }
    }

    // The user drives teach mode. Follow them to the window they opened.
    private fun teachNext(since: Long = elapsedRealtime()) {
        phase = Phase.OBSERVING
        service.clearCursor()
        strip.update(PipMood.THINKING, heading, text(R.string.agent_seeing))
        read(tree::sessionSource) { now ->
            if (!valid() || !strip.visible) return@read fail(R.string.agent_focus)
            if (now == null) {
                if (elapsedRealtime() - since < 3_000L) return@read later(160) { teachNext(since) }
                return@read fail(R.string.agent_private)
            }
            if (tree.isSettings(now)) return@read finish(text(R.string.agent_settings_private), PipMood.PAUSED)
            if (now != source) {
                source = now
                screen = null
                launched = null
            }
            observe()
        }
    }

    private fun fail(id: Int) = finish(text(id), PipMood.ERROR, reason = id)

    private fun finish(
        message: String, mood: PipMood, keepCursor: Boolean = false, verifiedLaunch: Boolean = false,
        state: Int = when (mood) {
            PipMood.DONE -> R.string.agent_done
            PipMood.PAUSED -> R.string.agent_handed_off
            else -> R.string.agent_stopped
        },
        reason: Int = 0
    ) {
        if (!active) return
        stop()
        record(when (mood) {
            PipMood.DONE -> TaskOutcome.DONE
            // A takeover reports why Pip stopped. There is no result to check.
            PipMood.PAUSED -> if (state == R.string.agent_stopped) TaskOutcome.STOPPED else TaskOutcome.CHECK
            else -> TaskOutcome.FAILED
        }, reason)
        if (!keepCursor) service.clearCursor()
        ink.clear()
        if (call != null) return call.finished(message, mood, if (keepCursor) source?.windowId else null)
        val resuming = (mood == PipMood.DONE || verifiedLaunch) &&
            source?.let { service.queueVoiceFollowUp(this, it) } == true
        if (!resuming) service.endVoiceFollowUp()
        strip.update(mood, text(if (resuming) R.string.pip_follow_up_soon else state), message,
            if (resuming) R.string.stop else R.string.close, finished = true, keepStop = resuming) {
            service.showHandle()
        }
        if (!resuming) main.postDelayed({ service.showHandle() }, 6_000L)
    }

    private fun stop() {
        active = false
        phase = Phase.FINISHED
        disconnect()
        advance()
        service.watchContent(false)
        main.removeCallbacksAndMessages(null)
        client?.cancel()
        client = null
        pendingClick = false
        screen = null
        apps = emptyList()
        namedApps = emptyList()
        availableApps = emptyList()
    }

    // Live call delegations come from the call model, not from the person.
    private fun record(outcome: TaskOutcome, reason: Int = 0) {
        if (recorded || call != null) return
        recorded = true
        val config = model.config
        val name = if (config.phone) text(R.string.provider_phone) else text(config.provider.title) + " · " + config.model
        service.recordTask(journal.record(goal, started, elapsedRealtime() - began, outcome,
            if (reason == 0) null else service.resources.getResourceEntryName(reason), name))
    }

    override fun close() {
        if (active) record(TaskOutcome.STOPPED)
        stop()
        source = null
        answer.close()
        ink.close()
        strip.close()
    }
}
