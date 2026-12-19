package dev.freedive

import android.os.Handler
import android.os.Looper
import org.json.JSONObject

// One persistent audio/video session, with at most one cancellable Android task.
internal class LiveConversation(
    private val controls: ControlService,
    private val model: ModelSession,
    private val send: (String) -> Boolean,
    private val end: (Int, Boolean) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val transcript = LiveTranscript()
    private var strip: AgentStrip? = null
    private var closed = false
    var task: Delegation? = null
        private set
    private var previous: PreviousExchange? = null
    private var previousWindow: Int? = null
    private class Pending(val id: String, val offset: Long, val window: Int?)
    private var pending: Pending? = null
    private var origin: Int? = null
    private var speaking = false
    private var caption = ""
    private var drawing: Delegation? = null
    private val reset = Runnable { show(controls.getString(R.string.call_prompt)) }

    fun connecting() = show(controls.getString(R.string.call_connecting), PipMood.THINKING)

    fun connected() = reset.run()

    fun displayChanged(started: Boolean) {
        // Keep the media session. Drop targets and overlays tied to the old bounds.
        origin = null
        pending?.let { begin(it, interrupted = true) }
        interrupt()
        drawing = null
        strip?.close()
        strip = null
        if (started) connected() else connecting()
    }

    private fun show(text: String, mood: PipMood = PipMood.LISTENING, pointWindow: Int? = null) {
        if (closed || task != null || drawing != null) return
        main.removeCallbacks(reset)
        val bar = strip ?: controls.liveStrip(pointWindow).also { strip = it }
        bar.update(mood, controls.getString(R.string.call_title), text, R.string.stop) {
            end(R.string.call_ended, false)
        }
    }

    fun event(event: JSONObject) {
        if (closed) return
        when (event.get("type") as String) {
            "session.input_transcript.delta" -> input(event)
            "session.output_transcript.delta" -> output(event)
            "session.delegation.created" -> delegate(event)
        }
    }

    private fun input(event: JSONObject) {
        val delta = event.get("delta") as String
        if (delta.isEmpty()) return
        val start = event.millis("start_ms")
        val finish = event.millis("end_ms")
        if ((pending != null || task != null) && parseCommand(delta) == Command.Stop) {
            return end(R.string.call_ended, false)
        }
        pending?.let {
            if (start > it.offset) begin(it, interrupted = true)
        }
        if (closed) return
        val spoken = delta.any { it.isLetterOrDigit() || it.isSurrogate() }
        val bindWindow = pending == null || transcript.text.isEmpty()
        val previousGoal = transcript.previousGoal
        if (!transcript.append(delta, start, finish)) {
            // Only a late fragment from this turn can invalidate the running task.
            if (spoken && task?.let { finish >= it.startMs } == true) {
                interrupt()
                reset.run()
            }
            return
        }
        previousGoal?.let { remember(it, "", null) }
        if (parseCommand(transcript.text) == Command.Stop) return end(R.string.call_ended, false)
        if (spoken) {
            interrupt()
            controls.clearCursor()
            drawing = null
            // A delayed transcript must not retarget a pending request.
            if (bindWindow) origin = controls.tree.activeWindowId()
        }
        speaking = false
        show(transcript.text.takeLast(95).ifBlank { controls.getString(R.string.call_prompt) })
        pending?.let {
            if (!transcript.awaitingSpeech(it.offset)) begin(it)
        }
    }

    private fun output(event: JSONObject) {
        if (!speaking) {
            if (pending == null) transcript.answered(event.millis("start_ms"))
            caption = ""
        }
        speaking = true
        caption = (caption + (event.get("delta") as String)).takeLast(95)
        show(caption, PipMood.WORKING)
        main.postDelayed(reset, 3500)
    }

    private fun delegate(event: JSONObject) {
        val request = event.getJSONObject("delegation")
        require(request.get("target") == "client" && request.get("type") == "delegation")
        val id = request.get("id") as String
        val offset = event.millis("offset_ms")
        if (pending?.id == id || transcript.hasSeen(id)) return
        if (pending != null || task != null) {
            transcript.reserve(id)
            return result(id, controls.getString(R.string.call_busy))
        }
        val next = Pending(id, offset, controls.tree.activeWindowId())
        pending = next
        // Wait for a missing suffix as well as a missing first fragment.
        if (transcript.awaitingSpeech(offset)) {
            main.postDelayed({ begin(next) }, 350)
        } else begin(next)
    }

    private fun begin(next: Pending, interrupted: Boolean = false) {
        if (closed || pending !== next) return
        pending = null
        val id = next.id
        if (transcript.startsAfter(next.offset)) {
            transcript.reserve(id)
            return result(id, controls.getString(R.string.call_interrupted))
        }
        val goal = try {
            transcript.delegate(id, next.offset)
        } catch (_: IllegalArgumentException) {
            return end(R.string.call_lost, false)
        }
        val window = origin
        origin = null
        if (interrupted) return result(id, controls.getString(R.string.call_interrupted))
        if (goal == null) return result(id, controls.getString(R.string.call_repeat))
        if (window == null || next.window != window || controls.tree.activeWindowId() != window) {
            return result(id, controls.getString(R.string.call_moved))
        }
        strip?.close()
        strip = null
        val delegation = Delegation(id, goal, transcript.startMs)
        task = delegation
        // A prior speaker goal can resolve references, but screen answers stay with their window.
        val context = previous?.let { if (previousWindow == window) it else PreviousExchange(it.goal, "") }
        previous = null
        if (!controls.beginAgent(goal, model, window, previous = context, call = delegation)) {
            delegation.finished(controls.getString(R.string.agent_focus), PipMood.ERROR)
        }
    }

    private fun interrupt() {
        val interrupted = task ?: return
        task = null
        controls.collapse()
        remember(interrupted.goal, "", null)
        result(interrupted.id, controls.getString(R.string.call_interrupted))
    }

    private fun remember(goal: String, answer: String, window: Int?) {
        previous = PreviousExchange(goal, answer)
        previousWindow = window
    }

    private fun result(id: String, message: String) {
        if (!send(liveResult(id, message))) end(R.string.call_lost, false)
    }

    // Only the task that owns an action or drawing may complete it.
    inner class Delegation(val id: String, val goal: String, val startMs: Long) {
        fun finished(message: String, mood: PipMood, pointWindow: Int? = null) {
            if (closed || task !== this) return
            task = null
            val answer = message.takeIf { mood == PipMood.DONE && validAnswerText(it) }.orEmpty()
            remember(goal, answer, controls.tree.activeWindowId())
            result(id, message)
            if (closed) return
            show(message, mood, pointWindow)
            main.postDelayed(reset, 3500)
        }

        fun keepDrawing(message: String) {
            if (closed || task !== this) return
            drawing = this
            finished(message, PipMood.DONE)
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
        main.removeCallbacksAndMessages(null)
        strip?.close()
        strip = null
        task = null
        drawing = null
        previous = null
        if (!keepResult) controls.collapse()
    }
}

private fun JSONObject.millis(field: String): Long {
    val value = get(field)
    require(value is Int || value is Long)
    return (value as Number).toLong().also { require(it in 0..610_000) }
}
