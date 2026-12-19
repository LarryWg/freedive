package dev.freedive

import android.os.Handler
import android.os.Looper
import android.os.SystemClock.elapsedRealtime
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

private const val STABLE_SPEECH_MS = 240L
private const val FRAME_INTERVAL_MS = 600L

// Request-based models can use the latest checked frame on their next turn.
internal data class ScreenFrame(val source: ControlScreen, val image: String, val capturedAt: Long) {
    fun forScreen(current: ControlScreen, now: Long): String? =
        image.takeIf { now - capturedAt in 0..FRAME_INTERVAL_MS && source.visionSafe && source.stillMatches(current) }
}

// Prediction and submission run on the same serial executor.
internal class PreparedStep(goal: String, private val client: PlannerClient? = null) {
    val turn = AgentTurn(goal, null, emptyList(), emptyList())
    @Volatile var result: PlannerResult? = null
    private val retired = AtomicBoolean()

    fun matches(goal: String) = goal == turn.goal
    fun accepts(final: AgentTurn) = !retired.get() && final == turn
    fun take(final: AgentTurn): PlannerResult? =
        if (accepts(final) && retired.compareAndSet(false, true)) result else null

    fun cancel() {
        retired.set(true)
        client?.cancel()
    }
}

internal class ListeningState(
    val channel: RealtimeChannel?,
    val prepared: PreparedStep? = null
) {
    fun cancel() {
        prepared?.cancel()
        channel?.close()
    }
}

// The mic and the run share one connection. Follow only the accepted foreground window.
internal class LiveFeed(
    private val service: ControlService,
    private val model: ModelSession,
    val channel: RealtimeChannel?,
    private val lost: () -> Unit,
    private val task: Boolean = false
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val images = service.agentVision
    @Volatile private var generation = 0
    private var window: Int? = null
    private var reading = false
    private var dirty = false
    private var lastFrame = 0L
    private var lastRead = 0L
    private var lastText: String? = null
    private var frame: ScreenFrame? = null
    private var partial: String? = null
    private var prepared: PreparedStep? = null
    private var editors: List<Int>? = null
    private val capture = Runnable { capture() }
    private val prepare = Runnable { prepareStep() }

    private fun valid(token: Int) = generation == token && ModelSession.current === model &&
        service.agentVision == images && service.agentScreenAccess && when {
            channel != null -> service.agentLive
            task -> images
            else -> service.earlyPlanning
        }

    fun imageFor(view: AgentScreen): String? {
        if (!valid(generation) || window != view.source.windowId) return null
        return frame?.forScreen(view.source, elapsedRealtime())
    }

    fun placementFor(source: SelectionSource): AgentScreen? {
        val current = frame?.source ?: return null
        if (!valid(generation) || window != source.windowId || current.windowId != source.windowId ||
            current.packageName != source.packageName) return null
        return current.forAgent(service.appLabel(source.packageName))
    }

    fun follow(id: Int?) {
        if (id == window) return
        generation++
        main.removeCallbacks(capture)
        main.removeCallbacks(prepare)
        window = id
        lastText = null
        partial = null
        frame = null
        lastFrame = 0L
        editors = null
        dirty = false
        reading = false
        if (id != null) main.post(capture)
    }

    fun listen(id: Int) = follow(id)

    fun speech(text: String) {
        if (text == partial) return
        main.removeCallbacks(prepare)
        partial = null
        if (window == null || !valid(generation) || !validAgentGoal(text) ||
            privateAnswer.containsMatchIn(text) || wantsEmailDraft(text)) return
        partial = text
        if (editors != null) channel?.speech(text)
        if (prepared == null && service.quickNavigation) main.postDelayed(prepare, STABLE_SPEECH_MS)
    }

    private fun prepareStep() {
        val text = partial ?: return
        val token = generation
        if (!valid(token) || !service.quickNavigation || service.tree.activeWindowId() != window) return
        val client = if (channel == null) model.predictionClient() ?: return else null
        val step = PreparedStep(text, client)
        prepared = step
        service.requests.execute {
            if (!valid(token)) return@execute
            step.result = channel?.next(step.turn) ?: client?.next(step.turn)
        }
    }

    fun changed(id: Int) {
        if (window != id) return
        frame = null
        if (reading) dirty = true else schedule(90)
    }

    private fun schedule(interval: Long) {
        main.removeCallbacks(capture)
        main.postDelayed(capture, (lastRead + interval - elapsedRealtime()).coerceAtLeast(0L))
    }

    private fun capture() {
        val id = window ?: return
        val token = generation
        if (!valid(token) || service.tree.activeWindowId() != id) return lost()
        lastRead = elapsedRealtime()
        reading = true
        dirty = false
        try {
            service.reads.execute {
                if (!valid(token)) return@execute
                val source = service.tree.sessionSource()?.takeIf { it.windowId == id }
                val screen = source?.let { service.tree.agentObservation(it) { valid(token) }?.screen }
                val view = screen?.takeUnless { it.requiresPerson() }?.forAgent(service.appLabel(screen.packageName))
                val text = if (channel == null) null else view?.let {
                    JSONObject().put("app", it.app).put("screen", it.rows()).toString()
                }
                main.post {
                    if (generation != token) return@post
                    if (source == null || !valid(token) || service.tree.activeWindowId() != id) return@post lost()
                    // The first snapshot can be late. No screen data leaves until it passes the checks.
                    if (screen == null && editors == null) return@post ready()
                    if (view == null || editors?.let { it != view.source.editorSizes } == true) {
                        return@post lost()
                    }
                    if (dirty) return@post ready()
                    if (editors == null) partial?.let { channel?.speech(it) }
                    editors = view.source.editorSizes
                    if (channel != null && text != null && lastText != text) {
                        channel.screen(text, null)
                        lastText = text
                        frame = null
                    }
                    if (!view.source.visionSafe) frame = null
                    if (images && (task || channel != null) && view.source.visionSafe &&
                        elapsedRealtime() - lastFrame >= FRAME_INTERVAL_MS) {
                        lastFrame = elapsedRealtime()
                        picture(token, source, view, text)
                    } else ready()
                }
            }
        } catch (_: RuntimeException) {
            main.post {
                reading = false
                if (generation == token) lost()
            }
        }
    }

    private fun picture(token: Int, source: SelectionSource, view: AgentScreen, text: String?) {
        service.agentImage(source) { image ->
            if (token != generation) return@agentImage
            if (image == null || !valid(token)) {
                frame = null
                return@agentImage ready()
            }
            try {
                service.reads.execute {
                    val result = runCatching { service.tree.agentObservation(source) { valid(token) } }.getOrNull()
                    main.post {
                        if (token != generation) return@post
                        val after = result?.screen ?: return@post lost()
                        if (!view.source.canRefresh(after) || !valid(token) ||
                            service.tree.activeWindowId() != source.windowId) return@post lost()
                        frame = if (!result.retried && !dirty && view.canShareImage(after)) {
                            if (text != null) channel?.screen(text, image)
                            ScreenFrame(after, image, lastFrame)
                        } else null
                        ready()
                    }
                }
            } catch (_: RuntimeException) {
                main.post { if (token == generation) lost() }
            }
        }
    }

    private fun ready() {
        reading = false
        schedule(if (dirty) 90 else FRAME_INTERVAL_MS)
    }

    override fun close() {
        follow(null)
        main.removeCallbacksAndMessages(null)
    }

    fun finish(goal: String?): ListeningState? {
        val step = prepared
        val next = when {
            goal == null || !valid(generation) -> null
            step == null || step.matches(goal) -> ListeningState(channel, step)
            // A completed turn has no pending events. Only reuse the connection.
            step.result != null && channel?.available == true -> ListeningState(channel)
            else -> null
        }
        close()
        if (step !== next?.prepared) step?.cancel()
        if (next == null) channel?.close()
        return next
    }
}

internal fun ControlService.appLabel(pkg: String) = runCatching {
    @Suppress("DEPRECATION")
    packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
}.getOrDefault("Current app")

internal fun List<LaunchableApp>.namedApps(service: ControlService, goal: String) =
    asSequence().filter { goal.supplies(it.label) && controlApp(it.packageName, service.packageName) }
        .map { it.label }.distinct().take(12).toList()
