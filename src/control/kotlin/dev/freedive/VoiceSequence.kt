package dev.freedive

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.edit

// Existing hands-free users must opt in separately to speech during a task.
internal var Context.interruptibleVoiceEnabled: Boolean
    get() = getSharedPreferences("control_options", Context.MODE_PRIVATE).getBoolean("interruptible_voice", false)
    set(value) = getSharedPreferences("control_options", Context.MODE_PRIVATE).edit {
        putBoolean("interruptible_voice", value)
    }

internal class VoiceSequence(
    private val service: ControlService, val model: ModelSession, val voice: LocalVoice, origin: SelectionSource
) : AutoCloseable {
    val flow = FollowUpVoice(SystemClock::elapsedRealtime)
    private val access = model.access
    private val interruptible = service.interruptibleVoiceEnabled
    val watchEdits = access != ScreenAccess.GOAL
    var changedApp = false
        private set
    private var source: SelectionSource? = origin
    private class Monitor(val goal: String, val strip: AgentStrip)
    private var monitoring: Monitor? = null
    private var keyboardPause: Monitor? = null
    private var correction: AgentStrip? = null
    private var monitorReady = false
    private var crossedWindow = false
    val voiceStatus get() = when {
        monitoring == null -> null
        monitorReady -> R.string.pill_listening
        else -> R.string.pill_starting
    }
    var previous: PreviousExchange? = null
        private set

    fun valid() = flow.live && ControlService.connected === service && service.followUpVoiceEnabled &&
        service.interruptibleVoiceEnabled == interruptible && !LiveCallService.active &&
        ModelSession.current === model && model.access == access && !model.config.isRealtime && model.config.isValid &&
        service.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
        service.getSystemService(PowerManager::class.java).isInteractive &&
        !service.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    fun submit(origin: SelectionSource): Boolean {
        if (origin != source || !valid() || !service.voiceWindowMatches(origin) || !flow.submit()) return false
        closeCorrection()
        crossedWindow = false
        return true
    }

    fun destinationReady(screen: ControlScreen) {
        if (!changedApp || !watchEdits || !valid()) return
        val exchange = previous ?: return
        val reference = exchange.reference ?: return
        previous = exchange.copy(reference = reference.beforeListening(screen))
    }

    fun complete(
        current: SelectionSource, goal: String, answer: String, drawing: InkDrawing?, interval: VerifiedInterval?,
        reference: PointedControl?, status: ExchangeStatus, returnPlace: ReturnPlace? = null,
        publicSearch: PublicSearchResult? = null, answeredAside: Boolean = false
    ): Boolean {
        if (!valid() || !flow.complete() || !stopMonitor()) return false
        if (current != source || crossedWindow) {
            changedApp = true
            previous = null
            remember(goal, "", status = status)
        } else {
            remember(goal, answer, drawing, status)
            if (answeredAside && status == ExchangeStatus.COMPLETE) previous = previous?.copy(answeredAside = true)
        }
        // A verified arrival can establish a new local target in the destination.
        if (status == ExchangeStatus.COMPLETE && watchEdits) {
            previous = previous?.copy(
                interval = interval?.takeIf {
                    current == source && it.window == current.windowId && it.pause?.belongsTo(current) != false
                },
                reference = reference?.takeIf { current == source && it.belongsTo(current) },
                returnPlace = returnPlace?.takeUnless { it.source.packageName == current.packageName }
            )
        }
        if (watchEdits && publicSearch != null) previous = previous?.copy(publicSearch = publicSearch)
        source = current
        return true
    }

    private fun remember(
        goal: String, answer: String, drawing: InkDrawing? = null, status: ExchangeStatus = ExchangeStatus.COMPLETE
    ) {
        previous = if (interruptible && !wantsEmailDraft(goal) && !privateAnswer.containsMatchIn(goal)) {
            previous.followedBy(goal, answer.takeIf(::validAnswerText).orEmpty(), status = status).copy(drawing = drawing)
        } else null
    }

    // One bounded utterance. A partial can stop the run, only a final can replace it.
    fun monitor(current: SelectionSource, goal: String, strip: AgentStrip, verifiedArrival: Boolean) {
        if (!interruptible || !strip.visible || !valid() || !service.voiceWindowMatches(current) ||
            wantsEmailDraft(goal) || correction != null) return
        if (verifiedArrival) {
            // An arbitrary focus change can retire a listener. Only a checked launch can replace it.
            if (!watchEdits || current == source) return
            if (!stopMonitor()) return service.endVoiceFollowUp()
            changedApp = true
            crossedWindow = true
            previous = null
            source = current
        } else if (current != source) return
        val listener = Monitor(goal, strip)
        monitoring = listener
        PipTiming.mark("monitor_start")
        monitorReady = false
        strip.refreshVoice()
        val feedback = object : LocalVoice.Feedback {
            override fun ready() {
                if (monitoring !== listener) return
                monitorReady = true
                strip.refreshVoice()
            }
            override fun level(rmsDb: Float) {
                if (correction != null) service.voiceLevel(rmsDb)
            }
            override fun processing() {
                if (interrupt(current, goal)) correction?.finishingVoice(model.config.model)
            }
            override fun speechStarted() {
                interrupt(current, goal)
            }
        }
        voice.start(feedback, { partial ->
            correction?.update(PipMood.LISTENING, model.config.model, partial.takeLast(95))
        }, { final ->
            if (!interrupt(current, goal)) return@start
            if (isVoiceFollowUpStop(final) || !validAgentGoal(final) ||
                !service.beginAgent(final, model, current.windowId, voiceSource = current)) {
                service.showHandle()
            }
        }, { message ->
            if (correction != null) {
                service.showHandle()
                Toast.makeText(service, message, Toast.LENGTH_SHORT).show()
            } else service.endVoiceFollowUp()
        })
    }

    private fun interrupt(current: SelectionSource, goal: String): Boolean {
        if (!valid() || !service.voiceWindowMatches(current)) {
            service.showHandle()
            return false
        }
        if (correction != null) return true
        if (monitoring == null || !flow.interrupt()) return false
        monitoring = null
        remember(goal, "", status = service.interruptionStatus)
        previous = previous?.copy(arrival = service.interruptedArrival)
        return try {
            // Retire every callback and approval before displaying the new words.
            val strip = service.liveStrip()
            correction = strip
            strip.outside = { service.showHandle() }
            strip.update(PipMood.LISTENING, model.config.model, service.getString(R.string.pip_follow_up_listening))
            PipTiming.mark("interrupted")
            true
        } catch (_: RuntimeException) {
            service.showHandle()
            false
        }
    }

    fun windowChanged() {
        if (monitoring == null && keyboardPause == null && correction == null && !flow.waiting) return
        val origin = source
        if (origin != null && service.voiceWindowMatches(origin)) {
            val interrupted = keyboardPause ?: return
            keyboardPause = null
            PipTiming.mark("monitor_uncovered")
            if (flow.running) monitor(origin, interrupted.goal, interrupted.strip, verifiedArrival = false)
            return
        }
        // A keyboard temporarily obscures the same app. Never carry a listener across an unknown window.
        val listener = monitoring ?: keyboardPause
        if (listener != null && origin != null && flow.running && valid() &&
            service.sameWindow(origin.windowId) && service.keyboardVisible(onFailure = false)) {
            if (monitoring != null) {
                if (!stopMonitor()) return service.endVoiceFollowUp()
                keyboardPause = listener
                PipTiming.mark("monitor_keyboard")
            }
            return
        }
        PipTiming.mark("monitor_window_lost")
        previous = null
        source = null
        if (correction != null || flow.waiting) service.showHandle()
        else if (!stopMonitor()) service.endVoiceFollowUp()
    }

    fun edited(window: Int) {
        if ((flow.listening || flow.waiting) && source?.windowId == window) service.showHandle()
    }

    private fun stopMonitor(): Boolean {
        keyboardPause = null
        val strip = monitoring?.strip ?: return true
        monitoring = null
        strip.refreshVoice()
        return voice.cancelForRestart()
    }

    private fun closeCorrection() {
        val strip = correction ?: return
        correction = null
        strip.close()
    }

    override fun close() {
        PipTiming.mark("voice_sequence_end")
        flow.stop()
        previous = null
        stopMonitor()
        closeCorrection()
        voice.cancel()
    }
}
