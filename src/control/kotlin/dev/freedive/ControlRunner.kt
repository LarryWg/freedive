package dev.freedive

import android.accessibilityservice.AccessibilityService
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock.elapsedRealtime
import android.widget.Toast
import dev.freedive.ControlStep.*

internal class ControlRunner(private val service: ControlService, private val panel: ControlPanel) {
    private val main = Handler(Looper.getMainLooper())
    private val tree get() = service.tree
    private var origin: ControlScreen? = null
    var observationSource: SelectionSource? = null
        private set
    var windowId: Int? = null
        private set
    private var client: PlannerClient? = null
    private var approval: (() -> Unit)? = null
    private var bill = ""
    @Volatile private var generation = 0L

    fun cancel() {
        generation++
        main.removeCallbacksAndMessages(null)
        client?.cancel()
        client = null
        approval = null
        bill = ""
    }

    private fun finish(message: String, clear: Boolean = false) {
        val cost = bill
        cancel()
        if (clear) {
            origin = null
            observationSource = null
            windowId = null
        }
        panel.done(message + cost, clear)
    }

    private fun completed(message: String) {
        val receipt = bill
        cancel()
        panel.completed(message + receipt, receipt.isNotEmpty())
    }

    private fun fail(reason: Int, clear: Boolean = false) = finish(service.getString(reason), clear)

    private fun <T> read(work: () -> T, ready: (T) -> Unit) {
        val job = generation
        service.reads.execute {
            if (job == generation) {
                val result = work()
                main.post { if (job == generation) ready(result) }
            }
        }
    }

    fun start() {
        read({
            tree.activeWindowId()?.let { id ->
                val source = tree.selectionSource()?.takeIf { it.windowId == id }
                Triple(id, tree.initialScreen(id), source)
            }
        }) { source ->
            if (source == null) return@read fail(R.string.screen_unavailable, true)
            windowId = source.first
            origin = source.second
            observationSource = source.third
            panel.showScreen(origin, observationSource != null)
            panel.checkWindow()
        }
    }

    fun inspect() {
        val screen = origin ?: return fail(R.string.screen_unavailable)
        cancel()
        panel.showLabels(screen)
    }

    fun run(text: String, quick: Boolean, model: ModelSession?, share: Boolean) {
        cancel()
        val command = controlSteps(text, panel.inspection)
        if (command?.singleOrNull() is Numbered && (model != null || origin == null || panel.inspection !== origin)) {
            return fail(R.string.screen_inspect_first)
        }
        if (command?.singleOrNull() == Stop) {
            service.showHandle()
            return
        }
        val annotation = if (command == null) screenAnnotation(text) else null
        val steps = if (model == null && command == null && annotation == null) {
            builtInAnswer(service, text)?.let { return finish(it) }
            val target = PersonalPhrases(service)[text] ?: return fail(R.string.screen_no_match)
            listOf(Open(target))
        } else command
        val selection = (steps?.singleOrNull() as? ReadSelection).takeIf { model == null }
        val launch = (command?.singleOrNull() as? Open).takeIf { model == null }
        val source = observationSource
        val originScreen = origin
        val goalOnly = model != null && !share
        if (if (selection != null || launch != null || goalOnly) source == null else originScreen == null) {
            return fail(R.string.screen_unavailable)
        }
        panel.working(service.getString(R.string.screen_checking))
        val job = generation
        val started = elapsedRealtime()
        main.postDelayed({ fail(R.string.preview_expired, true) }, Session.LIFETIME_MS)
        if (model == null && steps?.singleOrNull() is WaitFor && originScreen != null) {
            return advance(originScreen, ControlPlan(requireNotNull(steps), false, quick, started))
        }
        // Let the overlay finish folding and the app regain focus before reading.
        fun afterInput() {
            if (elapsedRealtime() - started < 2000 && (!panel.stopReady || service.keyboardVisible())) {
                main.postDelayed(::afterInput, 80)
                return
            }
            if (!panel.stopReady) return fail(R.string.screen_changed, true)
            // A handoff only needs the original app and window.
            if (source != null && (launch != null || goalOnly)) {
                fun focused() = tree.selectionSource() == source && !service.keyboardVisible()
                fun handoff(step: Open) {
                    if (elapsedRealtime() - started >= Session.LIFETIME_MS) fail(R.string.preview_expired, true)
                    else if (model != null && ModelSession.current !== model) fail(R.string.model_cancelled, true)
                    else if (!focused()) fail(R.string.screen_changed, true)
                    else navigate(step)
                }
                if (!focused()) return fail(R.string.screen_changed, true)
                if (model != null) {
                    askModel(model, text, emptyList()) { steps ->
                        val proposal = steps.singleOrNull() as? Open ?: return@askModel fail(R.string.model_format)
                        if (!focused()) return@askModel fail(R.string.screen_changed, true)
                        val search = quick && proposal.destination is WebSearch
                        val description = panel.describeLaunch(proposal)
                        if (search) {
                            panel.review(description, confirm = false)
                            main.postDelayed({ handoff(proposal) }, SEARCH_PREVIEW_MS)
                        } else {
                            panel.review(service.getString(R.string.screen_suggested, description) + bill)
                            approval = { handoff(proposal) }
                        }
                    }
                } else if (launch != null) {
                    if (quick && (launch.destination is Destination || panel.previewedSearch == launch.destination)) {
                        handoff(launch)
                    } else {
                        panel.review(panel.describeLaunch(launch))
                        approval = { handoff(launch) }
                    }
                }
                return
            }
            if (selection != null && source != null) {
                if (service.keyboardVisible()) return fail(R.string.screen_changed, true)
                read({ tree.selectedState(source, selection.label) { job == generation } }) { selected ->
                    if (tree.selectionSource() != source || service.keyboardVisible()) {
                        fail(R.string.screen_changed, true)
                    } else if (selected == null) fail(R.string.screen_no_selection)
                    else finish(service.getString(
                        if (selected) R.string.screen_selected else R.string.screen_not_selected, selection.label
                    ))
                }
                return
            }
            val before = originScreen ?: return fail(R.string.screen_unavailable)
            read(tree::snapshot) { fresh ->
                if (fresh != before) return@read fail(R.string.screen_changed, true)
                if (annotation != null) {
                    if (service.keyboardVisible()) return@read fail(R.string.screen_changed, true)
                    val target = annotation.label?.let { label ->
                        before.resolve(Point(label))?.takeUnless { it.editor }
                            ?: return@read fail(R.string.screen_missing)
                    }
                    cancel()
                    if (panel.annotate(annotation, target, before)) watchArtwork(before)
                    else fail(R.string.guide_no_space)
                    return@read
                }
                if (model == null) {
                    advance(before, ControlPlan(requireNotNull(steps), false, quick && command != null, started))
                } else {
                    askModel(model, text, before.shareableLabels()) { proposals ->
                        read(tree::snapshot) { latest ->
                            if (ModelSession.current !== model) fail(R.string.model_cancelled)
                            else if (latest != before) fail(R.string.screen_changed, true)
                            else advance(before, ControlPlan(proposals, true, false, started))
                        }
                    }
                }
            }
        }
        main.postDelayed(::afterInput, 220)
    }

    private fun askModel(model: ModelSession, text: String, labels: List<String>, ready: (List<ControlStep>) -> Unit) {
        if (ModelSession.current !== model) return fail(R.string.model_cancelled)
        plannerInputError(text, labels)?.let {
            return fail(if (it == PlannerError.REFUSED) R.string.model_refused else R.string.model_invalid)
        }
        val job = generation
        val request = model.newRequest()
        client = request
        panel.working(service.getString(R.string.model_pending, model.config.model))
        service.requests.execute {
            if (job != generation) return@execute
            if (ModelSession.current !== model) request.cancel()
            val reply = request.plan(text, labels)
            main.post {
                if (job != generation || client !== request) return@post
                client = null
                bill = "\n" + model.usage(service, reply.usage)
                if (ModelSession.current !== model) return@post fail(R.string.model_cancelled)
                reply.problem()?.let { return@post fail(it) }
                if (reply.steps.size > 1 && reply.steps.any { it is Point || it is Open }) {
                    return@post fail(R.string.model_format)
                }
                ready(reply.steps)
            }
        }
    }

    // A feed can refresh without changing window id. While the short-lived
    // artwork is up, allow only one read at a time. Stop cancels the chain.
    private fun watchArtwork(before: ControlScreen) {
        main.postDelayed({
            read(tree::snapshot) { latest ->
                if (latest != before || service.keyboardVisible()) service.showHandle()
                else watchArtwork(before)
            }
        }, 600)
    }

    fun confirm() {
        val accept = approval ?: return
        approval = null
        accept()
    }

    private fun advance(screen: ControlScreen, plan: ControlPlan) {
        if (!plan.valid(elapsedRealtime())) return fail(R.string.preview_expired, true)
        if (!plan.prepareSearch(screen)) {
            if (plan.current is Search) return fail(R.string.screen_no_search)
            return fail(R.string.screen_changed, true)
        }
        if (plan.until != null && seekFinished(screen, plan.until, exhausted = false)) return
        val step = plan.current
        val position = service.getString(R.string.screen_progress, plan.position + 1, plan.steps.size,
            panel.describe(plan.until ?: step, screen))
        when (screen.decision(step, plan.model, plan.quick)) {
            Decision.MISSING -> fail(R.string.screen_missing)
            Decision.MANUAL -> fail(R.string.screen_manual)
            Decision.DIRECT -> act(screen, plan, position)
            Decision.REVIEW -> {
                val description = if (plan.model) service.getString(R.string.screen_suggested, position) else position
                val remaining = if (plan.until != null) "" else plan.steps.drop(plan.position + 1)
                    .joinToString(" → ") { panel.describe(it, screen) }
                val next = if (remaining.isEmpty()) "" else "\n" + service.getString(R.string.screen_remaining, remaining)
                panel.review(service.getString(R.string.screen_approval, screen.packageName, description) + next + bill)
                approval = {
                    panel.working(service.getString(R.string.screen_checking))
                    read(tree::snapshot) { current ->
                        if (current != screen) fail(R.string.screen_changed, true)
                        else act(screen, plan, position)
                    }
                }
            }
        }
    }

    private fun seekFinished(screen: ControlScreen, seek: ScrollUntil, exhausted: Boolean): Boolean {
        when (screen.match(WaitFor(seek.label))) {
            LabelMatch.FOUND -> {
                val target = screen.resolve(Point(seek.label)) ?: return false
                point(screen, target, service.getString(R.string.screen_found, target.label))
            }
            LabelMatch.UNAVAILABLE -> fail(R.string.screen_missing)
            LabelMatch.ABSENT -> {
                if (!exhausted && screen.resolve(Scroll(seek.direction)) != null) return false
                finish(service.getString(R.string.screen_seek_end, seek.label))
            }
        }
        return true
    }

    private fun point(screen: ControlScreen, target: ControlTarget, description: String) {
        val job = generation
        service.fly(target, Point(target.label)) {
            if (job != generation) return@fly
            read(tree::snapshot) { fresh ->
                if (fresh != screen) fail(R.string.screen_changed, true)
                else finish(description)
            }
        }
    }

    private fun act(screen: ControlScreen, plan: ControlPlan, position: String) {
        if (!plan.valid(elapsedRealtime())) return fail(R.string.preview_expired, true)
        val step = plan.current
        if (step.isPoint) {
            val target = screen.resolve(step) ?: return fail(R.string.screen_missing)
            return point(screen, target, service.getString(R.string.screen_marked, target.label))
        }
        when (step) {
            Inspect -> inspect()
            Stop -> service.showHandle()
            is ReadRow -> {
                val answer = screen.rowAnswer(step)
                    ?: return fail(if (step.durationOnly) R.string.screen_no_duration else R.string.screen_no_row)
                finish(answer)
            }
            is WaitFor -> {
                panel.working(position)
                observe(screen, plan, step)
            }
            is Open, Back, Home, Recents -> navigate(step)
            is Pinch, is DoubleTap -> {
                val target = screen.resolve(step) ?: return fail(R.string.screen_missing)
                panel.working(position)
                val job = generation
                val origin = SelectionSource(screen.windowId, screen.packageName)
                fun running() = job == generation && plan.valid(elapsedRealtime())
                fun done(sent: Boolean) {
                    if (job != generation) return
                    if (sent) verify(screen, plan, elapsedRealtime()) else fail(R.string.screen_not_accepted, true)
                }
                if (step is Pinch) {
                    service.agentPinch(origin, screen, target, step.zoomIn, { panel.bounds }, ::running, ::done, tree::snapshot)
                } else service.agentDoubleTap(origin, screen, target, { panel.bounds }, ::running, ::done, tree::snapshot)
            }
            else -> {
                val target = screen.resolve(step) ?: return fail(R.string.screen_missing)
                panel.working(position)
                val job = generation
                val drop = if (step is Drag) screen.resolve(Point(step.destination)) else null
                service.fly(target, step, drop) {
                    if (job != generation) return@fly
                    if (!plan.valid(elapsedRealtime())) return@fly fail(R.string.preview_expired, true)
                    panel.clicking = step is Tap || step is TapAt || step is Numbered
                    read({
                        tree.perform(screen, step, plan.entries) { job == generation && plan.valid(elapsedRealtime()) }
                    }) { accepted ->
                        if (!accepted) fail(R.string.screen_not_accepted, true)
                        else verify(screen, plan, elapsedRealtime())
                    }
                }
            }
        }
    }

    private fun verify(before: ControlScreen, plan: ControlPlan, since: Long) {
        val step = plan.current
        val next = plan.steps.getOrNull(plan.position + 1)
        if (next is ReadRow) return observe(before, plan, WaitFor(next.label), next)
        main.postDelayed({
            panel.clicking = false
            read({ tree.observedAfter(before, step, next) }) { current ->
                if (current != null && !before.sameApp(current)) return@read fail(R.string.screen_handoff, true)
                if (current == null) {
                    if (elapsedRealtime() - since < 3_000) verify(before, plan, since)
                    else fail(R.string.screen_unverified, true)
                    return@read
                }
                origin = current
                panel.changed(current, clearNumber = step is Numbered)
                if (plan.last) {
                    if (plan.until != null) {
                        seekFinished(current, plan.until, exhausted = true)
                        return@read
                    }
                    val message = if (step is Type) R.string.screen_verified else R.string.screen_finished
                    completed(service.getString(message, plan.position + 1, plan.steps.size))
                } else {
                    plan.advance(before)
                    if (plan.current is WaitFor) return@read advance(current, plan)
                    // A moving target must settle before the next action.
                    main.postDelayed({
                        read(tree::snapshot) { fresh ->
                            if (fresh != current) fail(R.string.screen_changed, true)
                            else advance(current, plan)
                        }
                    }, 180)
                }
            }
        }, if (plan.current is Scroll) 400L else 200L)
    }

    private fun observe(before: ControlScreen, plan: ControlPlan, step: WaitFor, row: ReadRow? = null) {
        // A lookup must keep its exact verified editor and query throughout the wait.
        val entry = if (row == null) null else plan.entries.singleOrNull()?.takeIf { it.text == row.label }
            ?: return fail(R.string.screen_changed, true)
        var candidate: ControlScreen? = null
        val deadline = plan.waitDeadline(elapsedRealtime())
        fun timeout() {
            if (!plan.valid(elapsedRealtime())) return fail(R.string.preview_expired, true)
            if (row != null) return fail(R.string.screen_no_row, true)
            finish(service.getString(R.string.screen_wait_timeout, step.label), true)
        }
        fun check() {
            if (elapsedRealtime() >= deadline) return timeout()
            read({ tree.snapshot(entry) }) { current ->
                panel.clicking = false
                if (elapsedRealtime() >= deadline) return@read timeout()
                if (current == null || !before.sameApp(current)) return@read fail(R.string.screen_changed, true)
                val match = current.match(step)
                if (match == LabelMatch.UNAVAILABLE) return@read fail(R.string.screen_missing, true)
                // Lists often paint the title before the rest of its row. Never retry the tap.
                if (match == LabelMatch.ABSENT || row != null &&
                    (current != candidate || !before.canContinue(plan.current, row, current))) {
                    candidate = current
                    main.postDelayed({ check() }, 200)
                    return@read
                }
                origin = current
                panel.changed(current)
                if (row != null) {
                    plan.advance(before)
                    return@read advance(current, plan)
                }
                val result = service.getString(R.string.screen_found, step.label)
                finish(service.getString(R.string.screen_progress, plan.position + 1, plan.steps.size, result))
            }
        }
        // Expire even if a read is still in flight. Stop cancels both callbacks.
        main.postDelayed({ timeout() }, (deadline - elapsedRealtime()).coerceAtLeast(0))
        if (row == null) main.postDelayed({ check() }, 220) else check()
    }

    private fun navigate(step: ControlStep) {
        val accepted = try {
            when (step) {
                Back -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                Recents -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                Home -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                is Open -> {
                    val destination = step.destination
                    val request = destination.intent(service)
                    val intent = if (destination is Destination && destination.isSettingsPage) {
                        request.action?.let(service::settingsIntent) ?: throw ActivityNotFoundException()
                    } else request
                    service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }
                else -> false
            }
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (accepted) {
            service.showHandle()
            Toast.makeText(service, R.string.screen_handoff, Toast.LENGTH_SHORT).show()
        } else fail(R.string.screen_not_accepted, true)
    }
}
