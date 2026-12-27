package dev.freedive

import android.os.Handler
import android.os.Looper
import org.json.JSONObject

// One persistent audio/video session, with at most one cancellable Android task.
internal class LiveConversation(
    private val controls: ControlService,
    private val model: ModelSession,
    private val online: () -> Boolean,
    private val send: (String) -> Boolean,
    private val end: (Int, Boolean) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val transcript = LiveTranscript()
    private val captions = if (model.config.provider == ModelProvider.GEMINI) GeminiCaptions() else null
    private var strip: AgentStrip? = null
    private var closed = false
    @Volatile var task: Delegation? = null
        private set
    private var previous: PreviousExchange? = null
    private var previousWindow: Int? = null
    private class Pending(val id: String, val offset: Long, val window: Int?, val prefixLength: Int)
    private var pending: Pending? = null
    private var origin: Int? = null
    private var crossedWindow = false
    private var speaking = false
    private var caption = ""
    private val replies = AnswerOverlay(controls, controls.getSystemService(android.view.WindowManager::class.java),
        liveBounds = { strip?.bounds })
    private var lastOutput = -1L
    private val transcriptEvents = linkedSetOf<String>()
    private var drawing: Delegation? = null
    private val reset = Runnable {
        speaking = false
        show(controls.getString(R.string.call_prompt))
    }

    fun connecting() = show(controls.getString(
        if (captions == null) R.string.call_connecting else R.string.gemini_connecting
    ), PipMood.THINKING)

    fun connected() = reset.run()

    fun displayChanged(started: Boolean) {
        replies.close()
        speaking = false
        // Keep the media session. Drop targets and overlays tied to the old bounds.
        origin = null
        pending?.let { begin(it, interrupted = true) }
        transcript.displayChanged()
        captions?.displayChanged()
        interrupt()
        previous = previous?.withoutScreen()
        previousWindow = null
        drawing = null
        strip?.close()
        strip = null
        if (started) connected() else connecting()
    }

    private fun show(text: String, mood: PipMood = PipMood.LISTENING, pointWindow: Int? = null) {
        if (closed || task != null || drawing != null) return
        main.removeCallbacks(reset)
        val bar = strip ?: controls.liveStrip(pointWindow, sharing = true).also {
            strip = it
            it.onBoundsChange = { replies.windowsChanged() }
        }
        bar.update(mood, controls.getString(R.string.call_title), text, R.string.stop) {
            end(R.string.call_ended, false)
        }
    }

    fun event(event: JSONObject) {
        if (closed) return
        if (captions != null) {
            val update = captions.read(event) ?: return
            if (update.stop) return end(R.string.call_ended, false)
            if (update.speaking) presentCaption(update.text)
            else {
                replies.close()
                speaking = false
                show(update.text.ifBlank { controls.getString(R.string.call_prompt) })
                if (update.text.isNotBlank()) main.postDelayed(reset, 3500)
            }
            return
        }
        when (val type = event.get("type") as String) {
            "session.input_transcript.delta", "session.output_transcript.delta" -> {
                // A repeated event is a replay. Repeated spoken words are valid.
                if (event.has("event_id")) {
                    val id = event.get("event_id") as String
                    require(id.isVisibleValue(256))
                    if (!transcriptEvents.add(id)) return
                    if (transcriptEvents.size > 1024) transcriptEvents.remove(transcriptEvents.first())
                }
                if (type == "session.input_transcript.delta") input(event) else output(event)
            }
            "session.delegation.created" -> delegate(event)
        }
    }

    private fun input(event: JSONObject) {
        if (!event.isNull("client_event_id")) return
        val delta = event.get("delta") as String
        if (delta.isEmpty()) return
        val start = event.millis("start_ms")
        val finish = event.millis("end_ms")
        require(start <= finish)
        if (start == finish) return
        val spoken = delta.any { it.isLetterOrDigit() || it.isSurrogate() }
        val active = task
        if (active != null && start < active.speech.startMs) {
            if (spoken && transcript.rejectLatePrefix(active.speech, start, finish)) {
                interrupt(incomplete = true)
                reset.run()
            }
            return
        }
        if (transcript.stopAfterPause(delta, start, finish)) return end(R.string.call_ended, false)
        pending?.let {
            if (start >= it.offset) begin(it, interrupted = true)
        }
        if (closed) return
        val first = transcript.text.isEmpty()
        val bindWindow = pending == null || first
        val previousGoal = transcript.previousGoalBefore(start)
        if (!transcript.append(delta, start, finish)) {
            // Only a late fragment from this turn can invalidate the running task.
            if (spoken && task != null) {
                if (isVoiceFollowUpStop(delta)) return end(R.string.call_ended, false)
                interrupt(incomplete = true)
                reset.run()
            }
            return
        }
        previousGoal?.let { remember(it, "", origin) }
        // Stop may arrive in several fragments while we wait for a missing suffix.
        val text = transcript.text
        if (isVoiceFollowUpStop(text) || pending?.let {
                isVoiceFollowUpStop(delta) || isVoiceFollowUpStop(text.drop(it.prefixLength))
            } == true) {
            return end(R.string.call_ended, false)
        }
        if (spoken) {
            replies.close()
            if (first || previousGoal != null) PipTiming.mark("live_input")
            interrupt()
            if (closed) return
            controls.clearCursor()
            drawing = null
            val current = controls.tree.activeWindowId()
            // A fragment overlapping an answer can restore the earlier words.
            val continuation = !first || transcript.startMs < start
            crossedWindow = continuation && (crossedWindow || origin != current)
            // A delayed transcript must not retarget a pending request.
            if (bindWindow) origin = current
        }
        speaking = false
        show(text.takeLast(95).ifBlank { controls.getString(R.string.call_prompt) })
        pending?.let {
            if (!transcript.awaitingSpeech(it.offset)) begin(it)
        }
    }

    private fun output(event: JSONObject) {
        val start = event.millis("start_ms")
        val finish = event.millis("end_ms")
        require(start <= finish)
        if (finish < lastOutput || start == finish) return
        val continuation = start <= lastOutput
        lastOutput = finish
        if (pending != null || task != null || drawing != null) return
        if (!speaking) {
            if (continuation || !transcript.answered(start)) return
            caption = ""
        }
        caption = (caption + (event.get("delta") as String)).takeLast(1600)
        presentCaption(caption)
    }

    private fun presentCaption(words: String, result: PipMood? = null) {
        if (closed || task != null || pending != null || drawing != null) return
        val newTurn = !speaking || result != null
        if (newTurn) {
            show(controls.getString(if (captions == null) R.string.call_active else R.string.gemini_active), result ?: PipMood.SPEAKING)
        }
        replies.showCaption(words.trim(), newTurn)
        speaking = result == null
        main.removeCallbacks(reset)
        main.postDelayed(reset, 3500)
    }

    private fun delegate(event: JSONObject) {
        val request = event.getJSONObject("delegation")
        require(request.get("target") == "client" && request.get("type") == "delegation")
        val id = request.get("id") as String
        require(id.isVisibleValue(256))
        val offset = event.millis("offset_ms")
        if (pending?.id == id || transcript.hasSeen(id)) return
        PipTiming.mark("live_delegate")
        if (pending != null || task?.let { offset <= it.offset } == true) {
            transcript.reserve(id)
            return result(id, controls.getString(R.string.call_busy), quiet = true)
        }
        replies.close()
        speaking = false
        // Suppress routine acknowledgments while the phone checks the request.
        result(id, "", quiet = true)
        if (closed) return
        val next = Pending(id, offset, controls.tree.activeWindowId(), transcript.text.length)
        pending = next
        // Wait for a missing suffix as well as a missing first fragment.
        if (transcript.awaitingSpeech(offset)) {
            transcript.expectSuffix()
            main.postDelayed({ begin(next) }, 350)
        } else begin(next)
    }

    private fun begin(next: Pending, interrupted: Boolean = false) {
        if (closed || pending !== next) return
        pending = null
        val id = next.id
        val goal = try {
            if (transcript.startsAfter(next.offset) || task != null) {
                transcript.reserve(id)
                return result(id, controls.getString(R.string.call_interrupted), quiet = true)
            }
            transcript.delegate(id, next.offset)
        } catch (_: IllegalArgumentException) {
            return end(R.string.call_lost, false)
        }
        val window = origin
        val moved = crossedWindow
        origin = null
        crossedWindow = false
        if (interrupted || !online() || goal == null || window == null || next.window != window ||
            controls.tree.activeWindowId() != window || moved && !AgentProgress(goal).singleRead) {
            // An incomplete turn cannot leave an older target available to “open it”.
            previous = null
            previousWindow = null
            val notice = when {
                interrupted -> R.string.call_interrupted
                goal == null -> R.string.call_repeat
                else -> R.string.call_moved
            }
            return result(id, controls.getString(notice), quiet = interrupted)
        }
        strip?.close()
        strip = null
        val delegation = Delegation(id, goal, transcript.boundary, next.offset, moved)
        task = delegation
        // A prior speaker goal can resolve references, but screen answers stay with their window.
        val context = when {
            moved && !goal.asksAboutInterruption() -> null
            moved || previousWindow != window -> previous?.withoutScreen()
            else -> previous
        }
        previous = context
        previousWindow = window
        if (!controls.beginAgent(goal, model, window, previous = context, call = delegation)) {
            delegation.finished(controls.getString(R.string.agent_focus), PipMood.ERROR, status = ExchangeStatus.BLOCKED)
        }
    }

    private fun interrupt(incomplete: Boolean = false) {
        val interrupted = task ?: return
        val status = controls.interruptionStatus
        val arrival = controls.interruptedArrival
        task = null
        controls.clearTurn()
        PipTiming.mark("interrupted")
        if (incomplete) {
            previous = null
            previousWindow = null
        } else {
            remember(interrupted.goal, "", arrival?.source?.windowId ?: previousWindow, status)
            previous = previous?.copy(arrival = arrival)
        }
        val reason = if (status == ExchangeStatus.UNVERIFIED) R.string.agent_unverified else R.string.call_interrupted
        result(interrupted.id, controls.getString(reason), quiet = true)
    }

    private fun remember(goal: String, answer: String, window: Int?, status: ExchangeStatus = ExchangeStatus.COMPLETE) {
        previous = if (wantsEmailDraft(goal) || privateAnswer.containsMatchIn(goal)) null
            else previous?.takeIf { window != null && previousWindow == window }.followedBy(goal, answer, status = status)
        previousWindow = window
    }

    private fun result(id: String, message: String, quiet: Boolean = false) {
        if (!send(liveResult(id, message, quiet))) end(R.string.call_lost, false)
    }

    // Only the task that owns an action or drawing may complete it.
    inner class Delegation(
        val id: String, val goal: String, val speech: LiveTranscript.Boundary, val offset: Long, val crossedWindow: Boolean
    ) {
        // A peer can close on another thread before its UI cleanup runs.
        fun canDispatch() = task === this && online()

        fun finished(
            message: String, mood: PipMood, pointWindow: Int? = null,
            status: ExchangeStatus = ExchangeStatus.COMPLETE, artwork: InkDrawing? = null,
            interval: VerifiedInterval? = null, reference: PointedControl? = null, returnPlace: ReturnPlace? = null,
            publicSearch: PublicSearchResult? = null, clarification: Boolean = false, answeredAside: Boolean = false
        ) {
            if (closed || task !== this) return
            task = null
            val outcome = if (mood != PipMood.DONE && status == ExchangeStatus.COMPLETE) ExchangeStatus.UNVERIFIED else status
            val retain = clarification || outcome == ExchangeStatus.COMPLETE || outcome == ExchangeStatus.REPLIED
            val answer = message.takeIf { retain && validAnswerText(it) }.orEmpty()
            remember(goal, answer, controls.tree.activeWindowId(), outcome)
            if (publicSearch != null) previous = previous?.copy(publicSearch = publicSearch)
            if (outcome == ExchangeStatus.COMPLETE) previous = previous?.copy(
                drawing = artwork, interval = interval, reference = reference, returnPlace = returnPlace,
                answeredAside = answeredAside && !crossedWindow
            )
            result(id, message)
            if (closed) return
            if (answer.isNotEmpty() && pointWindow == null) presentCaption(answer, mood)
            else {
                show(message, mood, pointWindow)
                main.postDelayed(reset, 3500)
            }
        }

        fun keepDrawing(
            message: String, artwork: InkDrawing? = null, status: ExchangeStatus = ExchangeStatus.COMPLETE
        ) {
            if (closed || task !== this) return
            drawing = this
            finished(message, if (status == ExchangeStatus.COMPLETE) PipMood.DONE else PipMood.PAUSED,
                status = status, artwork = artwork)
        }

        fun dismissDrawing() {
            if (closed || drawing !== this) return
            drawing = null
            reset.run()
        }

        fun handoff() {
            if (!closed && task === this) end(R.string.call_handoff, true)
        }
    }

    fun close(keepResult: Boolean) {
        if (closed) return
        closed = true
        replies.close()
        task = null
        main.removeCallbacksAndMessages(null)
        strip?.close()
        strip = null
        pending = null
        transcript.close()
        captions?.clear()
        transcriptEvents.clear()
        origin = null
        caption = ""
        speaking = false
        lastOutput = -1L
        drawing = null
        previous = null
        previousWindow = null
        if (!keepResult) controls.collapse()
    }
}

private fun JSONObject.millis(field: String): Long {
    val value = get(field)
    require(value is Int || value is Long)
    return (value as Number).toLong().also { require(it in 0..610_000) }
}
